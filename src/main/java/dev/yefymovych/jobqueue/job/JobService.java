package dev.yefymovych.jobqueue.job;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.yefymovych.jobqueue.config.JobQueueProperties;

import org.springframework.stereotype.Service;

/** What the REST API does with the queue. Workers talk to {@link JobRepository} directly. */
@Service
public class JobService {

    /** Payload size limit, matches the column size. */
    static final int MAX_PAYLOAD_LENGTH = 10_000;
    static final int MAX_TYPE_LENGTH = 100;

    private final JobRepository repository;
    private final JobQueueProperties properties;
    private final Clock clock;

    public JobService(JobRepository repository, JobQueueProperties properties, Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Adds a job. An unknown type is accepted here on purpose: handlers belong to the
     * workers, which may be a different deployment from the API. An unknown type is
     * detected when the job is executed.
     *
     * @param runAt       null means "as soon as possible"
     * @param maxAttempts null means the configured default
     */
    public Job enqueue(String type, String payloadJson, Instant runAt, Integer maxAttempts) {
        if (type == null || type.isBlank() || type.length() > MAX_TYPE_LENGTH) {
            throw new InvalidJobException("type must be between 1 and " + MAX_TYPE_LENGTH + " characters");
        }
        if (payloadJson.length() > MAX_PAYLOAD_LENGTH) {
            throw new InvalidJobException("payload must not be longer than " + MAX_PAYLOAD_LENGTH + " characters");
        }
        Instant now = clock.instant();
        return repository.insert(
                type,
                payloadJson,
                runAt != null ? runAt : now,
                maxAttempts != null ? maxAttempts : properties.retry().maxAttempts(),
                now);
    }

    public Job get(long id) {
        return repository.findById(id).orElseThrow(() -> new JobNotFoundException(id));
    }

    public List<Job> list(JobStatus status, String type, int page, int size) {
        return repository.search(status, type, size, (long) page * size);
    }

    public long count(JobStatus status, String type) {
        return repository.count(status, type);
    }

    /** DEAD to QUEUED with attempts reset. Any other status is a conflict. */
    public Job retry(long id) {
        Job job = get(id);
        if (job.status() != JobStatus.DEAD) {
            throw new JobStateException("Job " + id + " is " + job.status() + "; only DEAD jobs can be retried");
        }
        if (!repository.retryDead(id, clock.instant())) {
            // Somebody else changed the job between our read and our update.
            throw new JobStateException("Job " + id + " is no longer DEAD");
        }
        return get(id);
    }

    public QueueStats stats() {
        Map<JobStatus, Long> counts = repository.countByStatus();
        Instant now = clock.instant();
        Long age = repository.oldestQueuedRunAt()
                .map(oldest -> Math.max(0L, Duration.between(oldest, now).toSeconds()))
                .orElse(null);
        return new QueueStats(counts, age);
    }
}
