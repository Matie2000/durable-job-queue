package dev.yefymovych.jobqueue.handlers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobStatus;
import dev.yefymovych.jobqueue.support.AbstractQueueTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CounterIncrementHandlerTest extends AbstractQueueTest {

    @Autowired
    private CounterIncrementHandler handler;

    private static Job job(String payload) {
        Instant now = Instant.parse("2026-01-01T12:00:00Z");
        return new Job(1L, "counter.increment", payload, JobStatus.RUNNING, 1, 3, now, "w", now, null, now, null);
    }

    @Test
    void incrementsOnce() throws Exception {
        handler.handle(job("{\"counter\":\"orders\",\"key\":\"order-1\"}"));
        assertThat(handler.valueOf("orders")).isEqualTo(1);
    }

    @Test
    void sameKeyDeliveredTwiceCountsOnce() throws Exception {
        String payload = "{\"counter\":\"orders\",\"key\":\"order-1\"}";
        handler.handle(job(payload));
        handler.handle(job(payload)); // at-least-once delivery: the job ran again
        assertThat(handler.valueOf("orders")).isEqualTo(1);
    }

    @Test
    void differentKeysAreCountedSeparately() throws Exception {
        handler.handle(job("{\"counter\":\"orders\",\"key\":\"order-1\"}"));
        handler.handle(job("{\"counter\":\"orders\",\"key\":\"order-2\"}"));
        assertThat(handler.valueOf("orders")).isEqualTo(2);
    }

    @Test
    void missingKeyIsAFailure() {
        assertThatThrownBy(() -> handler.handle(job("{\"counter\":\"orders\"}")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("key");
    }

    @Test
    void unknownCounterReadsAsZero() {
        assertThat(handler.valueOf("nothing")).isZero();
    }
}
