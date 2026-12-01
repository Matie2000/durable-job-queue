package dev.yefymovych.jobqueue.worker;

import java.time.Duration;
import java.util.random.RandomGenerator;

import dev.yefymovych.jobqueue.config.JobQueueProperties;

import org.springframework.stereotype.Component;

/**
 * How long to wait before a failed job runs again: exponential growth with a cap, plus jitter.
 *
 * <pre>
 * delay  = min(maxDelay, baseDelay * 2^(attempts - 1))
 * result = delay + random(0 .. delay * jitterRatio)
 * </pre>
 *
 * Exponential growth gives a failing dependency time to recover. Jitter spreads out jobs
 * that failed at the same moment so they do not all retry in the same instant. The random
 * source is injected so tests can make the result deterministic. Jitter is added after the
 * cap, so the result can exceed maxDelay by at most the jitter ratio.
 */
@Component
public class BackoffPolicy {

    private final long baseMillis;
    private final long maxMillis;
    private final double jitterRatio;
    private final RandomGenerator random;

    public BackoffPolicy(JobQueueProperties properties, RandomGenerator random) {
        this.baseMillis = properties.retry().baseDelay().toMillis();
        this.maxMillis = properties.retry().maxDelay().toMillis();
        this.jitterRatio = properties.retry().jitterRatio();
        this.random = random;
    }

    /** @param attempts how many attempts have been made so far, at least 1 */
    public Duration delayFor(int attempts) {
        if (attempts < 1) {
            throw new IllegalArgumentException("attempts must be at least 1");
        }
        // Doubling in a loop that stops at the cap cannot overflow, unlike base * 2^n.
        long delay = baseMillis;
        for (int i = 1; i < attempts && delay < maxMillis; i++) {
            delay *= 2;
        }
        delay = Math.min(delay, maxMillis);
        long jitter = (long) (delay * jitterRatio * random.nextDouble());
        return Duration.ofMillis(delay + jitter);
    }
}
