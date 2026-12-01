package dev.yefymovych.jobqueue.config;

import java.time.Clock;
import java.time.Duration;
import java.util.random.RandomGenerator;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Time and randomness are injected so that tests can control them. */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    /**
     * The system clock rounded down to whole microseconds. Linux clocks report nanoseconds,
     * but PostgreSQL and H2 store microseconds, so a nanosecond timestamp would not equal
     * the value read back from the database. Ticking in microseconds avoids that.
     */
    @Bean
    Clock clock() {
        return Clock.tick(Clock.systemUTC(), Duration.ofNanos(1_000));
    }

    /** Random source for retry jitter. Tests replace it with a fixed one. */
    @Bean
    RandomGenerator randomGenerator() {
        return RandomGenerator.getDefault();
    }
}
