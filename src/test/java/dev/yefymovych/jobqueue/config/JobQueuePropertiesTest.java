package dev.yefymovych.jobqueue.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class JobQueuePropertiesTest {

    private static JobQueueProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate("jobqueue", JobQueueProperties.class);
    }

    private static JobQueueProperties.Retry retry(int maxAttempts, Duration base, Duration max, double jitter) {
        return new JobQueueProperties.Retry(maxAttempts, base, max, jitter);
    }

    private static JobQueueProperties withWorkers(int workers, int batch, Duration poll, Duration lease) {
        return new JobQueueProperties(true, workers, poll, batch, lease, Duration.ofSeconds(1),
                Duration.ofSeconds(1), retry(3, Duration.ofSeconds(1), Duration.ofSeconds(10), 0.1));
    }

    @Test
    void defaultsAreUsedWhenNothingIsConfigured() {
        JobQueueProperties properties = bind(Map.of());
        assertThat(properties.enabled()).isTrue();
        assertThat(properties.workerCount()).isEqualTo(4);
        assertThat(properties.batchSize()).isEqualTo(5);
        assertThat(properties.pollInterval()).isEqualTo(Duration.ofMillis(500));
        assertThat(properties.leaseDuration()).isEqualTo(Duration.ofSeconds(60));
        assertThat(properties.retry().maxAttempts()).isEqualTo(5);
        assertThat(properties.retry().baseDelay()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.retry().maxDelay()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void valuesCanBeOverridden() {
        JobQueueProperties properties = bind(Map.of(
                "jobqueue.enabled", "false",
                "jobqueue.worker-count", "8",
                "jobqueue.lease-duration", "2m",
                "jobqueue.retry.base-delay", "100ms"));
        assertThat(properties.enabled()).isFalse();
        assertThat(properties.workerCount()).isEqualTo(8);
        assertThat(properties.leaseDuration()).isEqualTo(Duration.ofMinutes(2));
        assertThat(properties.retry().baseDelay()).isEqualTo(Duration.ofMillis(100));
    }

    @Test
    void invalidPoolSettingsAreRejectedWithTheNameOfTheProperty() {
        assertThatThrownBy(() -> withWorkers(0, 5, Duration.ofSeconds(1), Duration.ofSeconds(30)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("worker-count");
        assertThatThrownBy(() -> withWorkers(1, 0, Duration.ofSeconds(1), Duration.ofSeconds(30)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("batch-size");
        assertThatThrownBy(() -> withWorkers(1, 1, Duration.ZERO, Duration.ofSeconds(30)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("poll-interval");
        assertThatThrownBy(() -> withWorkers(1, 1, Duration.ofSeconds(1), Duration.ofSeconds(-5)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("lease-duration");
    }

    @Test
    void maxDelaySmallerThanBaseDelayIsRejected() {
        assertThatThrownBy(() -> retry(3, Duration.ofSeconds(10), Duration.ofSeconds(5), 0.1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-delay");
    }

    @Test
    void jitterRatioOutsideZeroToOneIsRejected() {
        assertThatThrownBy(() -> retry(3, Duration.ofSeconds(1), Duration.ofSeconds(5), 1.5))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("jitter-ratio");
        assertThatThrownBy(() -> retry(3, Duration.ofSeconds(1), Duration.ofSeconds(5), -0.1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void zeroMaxAttemptsIsRejected() {
        assertThatThrownBy(() -> retry(0, Duration.ofSeconds(1), Duration.ofSeconds(5), 0.1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-attempts");
    }

    @Test
    void invalidValuesAreRejectedWhenBoundFromConfiguration() {
        assertThatThrownBy(() -> bind(Map.of("jobqueue.worker-count", "0")))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }
}
