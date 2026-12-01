package dev.yefymovych.jobqueue.job;

import java.util.Map;

/**
 * Snapshot of the queue.
 *
 * @param countsByStatus            number of jobs per status, zero for empty statuses
 * @param oldestQueuedAgeSeconds    how long the job that has waited longest has been due, or
 *                                  null when no job is queued; a QUEUED job whose run_at is in
 *                                  the future is not waiting yet, so the age is never negative
 */
public record QueueStats(Map<JobStatus, Long> countsByStatus, Long oldestQueuedAgeSeconds) {
}
