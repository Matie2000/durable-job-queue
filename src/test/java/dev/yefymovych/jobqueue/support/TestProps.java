package dev.yefymovych.jobqueue.support;

import java.time.Duration;

import dev.yefymovych.jobqueue.config.JobQueueProperties;

/** Builds {@link JobQueueProperties} for tests without Spring. */
public final class TestProps {

    private TestProps() {
    }

    public static JobQueueProperties defaults() {
        return pool(4, Duration.ofMillis(500), 5, Duration.ofSeconds(60));
    }

    public static JobQueueProperties pool(int workers, Duration poll, int batch, Duration lease) {
        return new JobQueueProperties(true, workers, poll, batch, lease, Duration.ofSeconds(20),
                Duration.ofSeconds(60), new JobQueueProperties.Retry(5, Duration.ofSeconds(2), Duration.ofMinutes(5), 0.2));
    }
}
