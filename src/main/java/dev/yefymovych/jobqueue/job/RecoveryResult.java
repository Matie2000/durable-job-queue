package dev.yefymovych.jobqueue.job;

/**
 * What one reaper run did.
 *
 * @param requeued jobs with an expired lease that went back to QUEUED
 * @param dead     jobs with an expired lease and no attempts left that became DEAD
 */
public record RecoveryResult(int requeued, int dead) {
}
