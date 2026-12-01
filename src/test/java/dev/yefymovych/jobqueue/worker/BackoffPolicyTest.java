package dev.yefymovych.jobqueue.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Random;

import dev.yefymovych.jobqueue.config.JobQueueProperties;
import dev.yefymovych.jobqueue.support.FixedRandom;

import org.junit.jupiter.api.Test;

class BackoffPolicyTest {

    private static BackoffPolicy policy(double jitterRatio, double randomValue) {
        JobQueueProperties properties = new JobQueueProperties(true, 1, Duration.ofSeconds(1), 1,
                Duration.ofSeconds(60), Duration.ofSeconds(10), Duration.ofSeconds(10),
                new JobQueueProperties.Retry(5, Duration.ofSeconds(2), Duration.ofSeconds(60), jitterRatio));
        return new BackoffPolicy(properties, new FixedRandom(randomValue));
    }

    @Test
    void firstFailureWaitsTheBaseDelay() {
        assertThat(policy(0.0, 0.0).delayFor(1)).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void delayDoublesWithEveryAttempt() {
        BackoffPolicy policy = policy(0.0, 0.0);
        assertThat(policy.delayFor(2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.delayFor(3)).isEqualTo(Duration.ofSeconds(8));
        assertThat(policy.delayFor(4)).isEqualTo(Duration.ofSeconds(16));
        assertThat(policy.delayFor(5)).isEqualTo(Duration.ofSeconds(32));
    }

    @Test
    void delayIsCappedAtMaxDelay() {
        BackoffPolicy policy = policy(0.0, 0.0);
        assertThat(policy.delayFor(6)).isEqualTo(Duration.ofSeconds(60));
        assertThat(policy.delayFor(7)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void hugeAttemptNumbersDoNotOverflow() {
        assertThat(policy(0.0, 0.0).delayFor(Integer.MAX_VALUE)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void noJitterWhenRandomReturnsZero() {
        assertThat(policy(0.2, 0.0).delayFor(3)).isEqualTo(Duration.ofSeconds(8));
    }

    @Test
    void jitterAddsUpToTheConfiguredRatio() {
        // random 0.5 with ratio 0.2 adds 10% of 8s = 800ms
        assertThat(policy(0.2, 0.5).delayFor(3)).isEqualTo(Duration.ofMillis(8_800));
    }

    @Test
    void jitterNeverReachesMoreThanTheRatio() {
        // nextDouble() is always below 1.0
        Duration delay = policy(0.2, Math.nextDown(1.0)).delayFor(3);
        assertThat(delay).isGreaterThanOrEqualTo(Duration.ofSeconds(8)).isLessThan(Duration.ofMillis(9_600));
    }

    @Test
    void jitterStaysWithinBoundsForManyRandomValues() {
        JobQueueProperties properties = new JobQueueProperties(true, 1, Duration.ofSeconds(1), 1,
                Duration.ofSeconds(60), Duration.ofSeconds(10), Duration.ofSeconds(10),
                new JobQueueProperties.Retry(5, Duration.ofSeconds(2), Duration.ofSeconds(60), 0.5));
        BackoffPolicy policy = new BackoffPolicy(properties, new Random(42));
        for (int attempt = 1; attempt <= 10; attempt++) {
            Duration withoutJitter = policy(0.0, 0.0).delayFor(attempt);
            Duration upperBound = withoutJitter.plus(withoutJitter.dividedBy(2));
            for (int repeat = 0; repeat < 200; repeat++) {
                assertThat(policy.delayFor(attempt))
                        .isGreaterThanOrEqualTo(withoutJitter)
                        .isLessThanOrEqualTo(upperBound);
            }
        }
    }

    @Test
    void sameRandomValueGivesSameDelay() {
        assertThat(policy(0.3, 0.7).delayFor(2)).isEqualTo(policy(0.3, 0.7).delayFor(2));
    }

    @Test
    void attemptsBelowOneAreRejected() {
        assertThatThrownBy(() -> policy(0.0, 0.0).delayFor(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
