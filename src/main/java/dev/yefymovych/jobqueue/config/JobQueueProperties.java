package dev.yefymovych.jobqueue.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * All tunable settings of the queue, bound from {@code jobqueue.*}.
 *
 * <p>Validation lives in the compact constructors: an invalid value makes the application
 * fail at startup with a clear message instead of misbehaving later.
 *
 * @param enabled         when false no worker threads and no reaper are started (used by tests)
 * @param workerCount     number of worker threads
 * @param pollInterval    how long an idle worker waits before polling again
 * @param batchSize       maximum number of jobs one claim takes
 * @param leaseDuration   how long a claimed job belongs to a worker before the reaper may take it back
 * @param shutdownTimeout how long to wait for running jobs during shutdown
 * @param reaperInterval  delay between two reaper runs
 * @param retry           retry and backoff settings
 */
@ConfigurationProperties("jobqueue")
public record JobQueueProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("4") int workerCount,
        @DefaultValue("500ms") Duration pollInterval,
        @DefaultValue("5") int batchSize,
        @DefaultValue("60s") Duration leaseDuration,
        @DefaultValue("20s") Duration shutdownTimeout,
        @DefaultValue("10s") Duration reaperInterval,
        @DefaultValue Retry retry) {

    public JobQueueProperties {
        requireAtLeast("jobqueue.worker-count", workerCount, 1);
        requireAtLeast("jobqueue.batch-size", batchSize, 1);
        requirePositive("jobqueue.poll-interval", pollInterval);
        requirePositive("jobqueue.lease-duration", leaseDuration);
        requirePositive("jobqueue.shutdown-timeout", shutdownTimeout);
        requirePositive("jobqueue.reaper-interval", reaperInterval);
    }

    /**
     * Retry settings.
     *
     * @param maxAttempts default number of attempts for a job that does not name its own
     * @param baseDelay   delay after the first failure
     * @param maxDelay    upper limit of the exponential delay (jitter is added on top)
     * @param jitterRatio random extra delay as a fraction of the delay, between 0 and 1
     */
    public record Retry(
            @DefaultValue("5") int maxAttempts,
            @DefaultValue("2s") Duration baseDelay,
            @DefaultValue("5m") Duration maxDelay,
            @DefaultValue("0.2") double jitterRatio) {

        public Retry {
            requireAtLeast("jobqueue.retry.max-attempts", maxAttempts, 1);
            requirePositive("jobqueue.retry.base-delay", baseDelay);
            requirePositive("jobqueue.retry.max-delay", maxDelay);
            if (maxDelay.compareTo(baseDelay) < 0) {
                throw new IllegalArgumentException("jobqueue.retry.max-delay must not be smaller than base-delay");
            }
            if (jitterRatio < 0.0 || jitterRatio > 1.0) {
                throw new IllegalArgumentException("jobqueue.retry.jitter-ratio must be between 0 and 1");
            }
        }
    }

    private static void requireAtLeast(String name, int value, int minimum) {
        if (value < minimum) {
            throw new IllegalArgumentException(name + " must be at least " + minimum + " but was " + value);
        }
    }

    private static void requirePositive(String name, Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be a positive duration but was " + value);
        }
    }
}
