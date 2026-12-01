package dev.yefymovych.jobqueue.handlers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobStatus;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Handlers that need no database. */
class DemoHandlersTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private static Job job(String type, String payload, int attempts) {
        Instant now = Instant.parse("2026-01-01T12:00:00Z");
        return new Job(1L, type, payload, JobStatus.RUNNING, attempts, 5, now, "w", now, null, now, null);
    }

    @Test
    void logMessageAlwaysSucceeds() {
        LogMessageHandler handler = new LogMessageHandler(mapper);
        assertThatCode(() -> handler.handle(job("log.message", "{\"message\":\"hi\"}", 1))).doesNotThrowAnyException();
        assertThatCode(() -> handler.handle(job("log.message", "{}", 1))).doesNotThrowAnyException();
    }

    @Test
    void flakyFailsWhileAttemptsAreWithinFailTimes() {
        FlakyHandler handler = new FlakyHandler(mapper);
        assertThatThrownBy(() -> handler.handle(job("flaky", "{\"failTimes\":2}", 1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("attempt 1");
        assertThatThrownBy(() -> handler.handle(job("flaky", "{\"failTimes\":2}", 2)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void flakySucceedsAfterFailTimesAttempts() {
        FlakyHandler handler = new FlakyHandler(mapper);
        assertThatCode(() -> handler.handle(job("flaky", "{\"failTimes\":2}", 3))).doesNotThrowAnyException();
    }

    @Test
    void flakyWithZeroFailTimesSucceedsImmediately() {
        FlakyHandler handler = new FlakyHandler(mapper);
        assertThatCode(() -> handler.handle(job("flaky", "{\"failTimes\":0}", 1))).doesNotThrowAnyException();
    }

    @Test
    void slowSleepsForTheRequestedTime() throws Exception {
        SlowHandler handler = new SlowHandler(mapper);
        long start = System.nanoTime();
        handler.handle(job("slow", "{\"millis\":50}", 1));
        assertThat((System.nanoTime() - start) / 1_000_000).isGreaterThanOrEqualTo(45);
    }

    @Test
    void slowRejectsTooLongSleep() {
        SlowHandler handler = new SlowHandler(mapper);
        assertThatThrownBy(() -> handler.handle(job("slow", "{\"millis\":3600000}", 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void handlersExposeTheirTypes() {
        assertThat(new LogMessageHandler(mapper).jobType()).isEqualTo("log.message");
        assertThat(new FlakyHandler(mapper).jobType()).isEqualTo("flaky");
        assertThat(new SlowHandler(mapper).jobType()).isEqualTo("slow");
    }
}
