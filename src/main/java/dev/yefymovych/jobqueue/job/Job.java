package dev.yefymovych.jobqueue.job;

import java.time.Instant;

/**
 * One row of the {@code jobs} table.
 *
 * @param id          database id, also the tie-breaker when two jobs have the same run_at
 * @param type        selects the handler
 * @param payload     JSON text handed to the handler
 * @param status      see {@link JobStatus}
 * @param attempts    how many times the job has been claimed (counted at claim time, so a
 *                    job that crashes its worker still uses up an attempt)
 * @param maxAttempts attempts allowed before the job becomes DEAD
 * @param runAt       earliest time the job may run
 * @param lockedBy    worker holding the lease, only while RUNNING
 * @param lockedUntil end of the lease, only while RUNNING
 * @param lastError   message of the most recent failure
 * @param createdAt   when the job was enqueued
 * @param finishedAt  when the job reached SUCCEEDED or DEAD
 */
public record Job(
        Long id,
        String type,
        String payload,
        JobStatus status,
        int attempts,
        int maxAttempts,
        Instant runAt,
        String lockedBy,
        Instant lockedUntil,
        String lastError,
        Instant createdAt,
        Instant finishedAt) {

    /** The state this job has in memory after a successful claim (mirrors the claim UPDATE). */
    Job claimedBy(String workerId, Instant leaseEnd) {
        return new Job(id, type, payload, JobStatus.RUNNING, attempts + 1, maxAttempts, runAt,
                workerId, leaseEnd, lastError, createdAt, finishedAt);
    }
}
