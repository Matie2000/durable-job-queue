package dev.yefymovych.jobqueue.job;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * All SQL of the queue lives here. Plain SQL through {@link JdbcClient} is used on
 * purpose: the claiming statement is the heart of the project and should be readable.
 *
 * <p>Every method that changes a job on behalf of a worker ({@code markSucceeded},
 * {@code markForRetry}, {@code markDead}, {@code release}) only succeeds while that worker
 * still owns the job, see {@link #updateIfStillOwner}.
 */
@Repository
public class JobRepository {

    private static final String COLUMNS = "id, type, payload, status, attempts, max_attempts, run_at, "
            + "locked_by, locked_until, last_error, created_at, finished_at";

    /**
     * The claim query. Read the README section "The claim query" for a line-by-line
     * explanation; the short version:
     * <ul>
     *   <li>only QUEUED jobs that are due ({@code run_at <= now}) are candidates;</li>
     *   <li>{@code ORDER BY run_at, id} makes the oldest due job go first, deterministically;</li>
     *   <li>{@code LIMIT} bounds the batch;</li>
     *   <li>{@code FOR UPDATE} locks the selected rows until the transaction ends;</li>
     *   <li>{@code SKIP LOCKED} makes a second worker silently pass over rows another worker
     *       has locked instead of waiting for them. So concurrent workers never block each
     *       other and never receive the same row.</li>
     * </ul>
     * The same text runs on PostgreSQL and on H2 in PostgreSQL mode.
     */
    static final String CLAIM_SQL = "SELECT " + COLUMNS + " FROM jobs "
            + "WHERE status = 'QUEUED' AND run_at <= ? "
            + "ORDER BY run_at, id "
            + "LIMIT ? "
            + "FOR UPDATE SKIP LOCKED";

    private final JdbcClient jdbc;

    public JobRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- enqueue and read

    public Job insert(String type, String payload, Instant runAt, int maxAttempts, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO jobs (type, payload, status, attempts, max_attempts, run_at, created_at) "
                        + "VALUES (?, ?, 'QUEUED', 0, ?, ?, ?)")
                .params(type, payload, maxAttempts, toDb(runAt), toDb(now))
                .update(keys, "id");
        long id = keys.getKey().longValue();
        return findById(id).orElseThrow();
    }

    public Optional<Job> findById(long id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM jobs WHERE id = ?")
                .param(id)
                .query(JobRepository::mapRow)
                .optional();
    }

    /** Newest first. Both filters are optional. */
    public List<Job> search(JobStatus status, String type, int limit, long offset) {
        Map<String, Object> params = new HashMap<>();
        String where = buildWhere(status, type, params);
        params.put("limit", limit);
        params.put("offset", offset);
        return jdbc.sql("SELECT " + COLUMNS + " FROM jobs" + where
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                .params(params)
                .query(JobRepository::mapRow)
                .list();
    }

    public long count(JobStatus status, String type) {
        Map<String, Object> params = new HashMap<>();
        String where = buildWhere(status, type, params);
        return jdbc.sql("SELECT COUNT(*) FROM jobs" + where)
                .params(params)
                .query(Long.class)
                .single();
    }

    private static String buildWhere(JobStatus status, String type, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (status != null) {
            where.append(" AND status = :status");
            params.put("status", status.name());
        }
        if (type != null) {
            where.append(" AND type = :type");
            params.put("type", type);
        }
        return where.toString();
    }

    // ---------------------------------------------------------------- claiming

    /**
     * Claims up to {@code limit} due jobs for one worker. This is one short transaction:
     * select-and-lock, update, commit. User code never runs inside it.
     *
     * <p>Attempts are incremented here, at claim time. Counting on claim (not on failure)
     * means a job that kills its worker every time (for example by running out of memory)
     * still runs out of attempts and ends up DEAD instead of looping forever.
     */
    @Transactional
    public List<Job> claimDue(String workerId, int limit, Instant now, Duration lease) {
        JobStatus.QUEUED.requireTransitionTo(JobStatus.RUNNING);
        List<Job> due = jdbc.sql(CLAIM_SQL)
                .params(toDb(now), limit)
                .query(JobRepository::mapRow)
                .list();
        if (due.isEmpty()) {
            return List.of();
        }
        Instant leaseEnd = now.plus(lease);
        List<Long> ids = due.stream().map(Job::id).toList();
        jdbc.sql("UPDATE jobs SET status = 'RUNNING', locked_by = :worker, locked_until = :until, "
                        + "attempts = attempts + 1 WHERE id IN (:ids)")
                .param("worker", workerId)
                .param("until", toDb(leaseEnd))
                .param("ids", ids)
                .update();
        return due.stream().map(job -> job.claimedBy(workerId, leaseEnd)).toList();
    }

    // ---------------------------------------------------------------- outcomes

    /** @return false when the worker no longer owns the job (its lease was taken over) */
    public boolean markSucceeded(Job claimed, Instant now) {
        return updateIfStillOwner(claimed, JobStatus.SUCCEEDED,
                "status = 'SUCCEEDED', locked_by = NULL, locked_until = NULL, finished_at = :now",
                Map.of("now", toDb(now)));
    }

    /** Puts a failed job back into the queue to run again at {@code runAt}. */
    public boolean markForRetry(Job claimed, Instant runAt, String error) {
        return updateIfStillOwner(claimed, JobStatus.QUEUED,
                "status = 'QUEUED', locked_by = NULL, locked_until = NULL, run_at = :runAt, last_error = :error",
                Map.of("runAt", toDb(runAt), "error", error));
    }

    public boolean markDead(Job claimed, String error, Instant now) {
        return updateIfStillOwner(claimed, JobStatus.DEAD,
                "status = 'DEAD', locked_by = NULL, locked_until = NULL, last_error = :error, finished_at = :now",
                Map.of("error", error, "now", toDb(now)));
    }

    /**
     * Gives back a claimed job that was never started (used during shutdown). The attempt
     * that was counted at claim time is taken back, because the job did not run.
     */
    public boolean release(Job claimed) {
        return updateIfStillOwner(claimed, JobStatus.QUEUED,
                "status = 'QUEUED', locked_by = NULL, locked_until = NULL, attempts = attempts - 1",
                Map.of());
    }

    /**
     * The guard against stale workers. The UPDATE only matches while
     * <ul>
     *   <li>{@code status = 'RUNNING'}: nobody finished or re-queued the job meanwhile;</li>
     *   <li>{@code locked_by = worker}: the lease still belongs to this worker;</li>
     *   <li>{@code attempts = n}: this is still the same attempt. After a lease takeover the
     *       attempts counter is higher, so even the same worker id cannot confuse an old
     *       attempt with a new one (a "fencing token").</li>
     * </ul>
     * If the update matches nothing, a newer owner exists and our result is discarded.
     */
    private boolean updateIfStillOwner(Job job, JobStatus target, String assignments, Map<String, Object> extra) {
        JobStatus.RUNNING.requireTransitionTo(target);
        Map<String, Object> params = new HashMap<>(extra);
        params.put("id", job.id());
        params.put("worker", job.lockedBy());
        params.put("attempts", job.attempts());
        int updated = jdbc.sql("UPDATE jobs SET " + assignments
                        + " WHERE id = :id AND status = 'RUNNING' AND locked_by = :worker AND attempts = :attempts")
                .params(params)
                .update();
        return updated == 1;
    }

    // ---------------------------------------------------------------- recovery

    /**
     * The reaper's work: jobs whose lease ran out (the worker presumably crashed or hung)
     * go back to QUEUED, or to DEAD if they have no attempts left. Both statements run in
     * one transaction; their conditions on {@code attempts} do not overlap.
     */
    @Transactional
    public RecoveryResult recoverExpiredLeases(Instant now) {
        JobStatus.RUNNING.requireTransitionTo(JobStatus.DEAD);
        JobStatus.RUNNING.requireTransitionTo(JobStatus.QUEUED);
        int dead = jdbc.sql("UPDATE jobs SET status = 'DEAD', locked_by = NULL, locked_until = NULL, "
                        + "finished_at = :now, last_error = 'Lease expired and no attempts left' "
                        + "WHERE status = 'RUNNING' AND locked_until < :now AND attempts >= max_attempts")
                .param("now", toDb(now))
                .update();
        int requeued = jdbc.sql("UPDATE jobs SET status = 'QUEUED', locked_by = NULL, locked_until = NULL, "
                        + "run_at = :now, last_error = 'Lease expired, worker presumed lost' "
                        + "WHERE status = 'RUNNING' AND locked_until < :now AND attempts < max_attempts")
                .param("now", toDb(now))
                .update();
        return new RecoveryResult(requeued, dead);
    }

    /** Manual retry: only a DEAD job qualifies; attempts start again from zero. */
    public boolean retryDead(long id, Instant now) {
        JobStatus.DEAD.requireTransitionTo(JobStatus.QUEUED);
        int updated = jdbc.sql("UPDATE jobs SET status = 'QUEUED', attempts = 0, run_at = :now, finished_at = NULL "
                        + "WHERE id = :id AND status = 'DEAD'")
                .param("now", toDb(now))
                .param("id", id)
                .update();
        return updated == 1;
    }

    // ---------------------------------------------------------------- statistics

    public Map<JobStatus, Long> countByStatus() {
        Map<JobStatus, Long> counts = new EnumMap<>(JobStatus.class);
        for (JobStatus status : JobStatus.values()) {
            counts.put(status, 0L);
        }
        jdbc.sql("SELECT status, COUNT(*) AS total FROM jobs GROUP BY status")
                .query((rs, rowNumber) -> {
                    counts.put(JobStatus.valueOf(rs.getString("status")), rs.getLong("total"));
                    return null;
                })
                .list();
        return counts;
    }

    public Optional<Instant> oldestQueuedRunAt() {
        return jdbc.sql("SELECT MIN(run_at) FROM jobs WHERE status = 'QUEUED'")
                .query((rs, rowNumber) -> {
                    OffsetDateTime value = rs.getObject(1, OffsetDateTime.class);
                    return value == null ? null : value.toInstant();
                })
                .optional();
    }

    // ---------------------------------------------------------------- mapping

    /**
     * pgjdbc cannot bind {@link Instant} directly, but it binds {@link OffsetDateTime}
     * (as does H2), so timestamps are converted at the edge of the database.
     */
    private static OffsetDateTime toDb(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Job mapRow(ResultSet rs, int rowNumber) throws SQLException {
        return new Job(
                rs.getLong("id"),
                rs.getString("type"),
                rs.getString("payload"),
                JobStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"),
                rs.getInt("max_attempts"),
                instant(rs, "run_at"),
                rs.getString("locked_by"),
                instant(rs, "locked_until"),
                rs.getString("last_error"),
                instant(rs, "created_at"),
                instant(rs, "finished_at"));
    }
}
