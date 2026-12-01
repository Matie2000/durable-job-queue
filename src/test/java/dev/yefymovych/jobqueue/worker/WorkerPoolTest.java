package dev.yefymovych.jobqueue.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobStatus;
import dev.yefymovych.jobqueue.support.AbstractQueueTest;
import dev.yefymovych.jobqueue.support.FixedRandom;
import dev.yefymovych.jobqueue.support.StubHandler;
import dev.yefymovych.jobqueue.support.TestProps;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Runs the real {@link WorkerPool} (threads and all) against the H2 database. Waiting is
 * always done on latches with a generous timeout, never with Thread.sleep.
 */
class WorkerPoolTest extends AbstractQueueTest {

    private static final long TIMEOUT_SECONDS = 60;

    @Autowired
    private Reaper reaper;

    private WorkerPool pool;

    private WorkerPool newPool(StubHandler handler, int workers, int batch) {
        HandlerRegistry registry = new HandlerRegistry(List.of(handler));
        JobProcessor processor = new JobProcessor(registry, repository,
                new BackoffPolicy(TestProps.defaults(), new FixedRandom(0.0)), clock);
        pool = new WorkerPool(TestProps.pool(workers, Duration.ofMillis(20), batch, Duration.ofMinutes(5)),
                repository, processor, reaper, clock);
        return pool;
    }

    @AfterEach
    void stopPool() {
        if (pool != null) {
            pool.stop();
        }
    }

    @Test
    void hundredJobsAreEachExecutedExactlyOnceAndSucceed() throws Exception {
        int jobCount = 100;
        CountDownLatch allHandled = new CountDownLatch(jobCount);
        StubHandler counting = new StubHandler("count", job -> allHandled.countDown());
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < jobCount; i++) {
            ids.add(jobService.enqueue("count", "{}", null, null).id());
        }

        newPool(counting, 4, 5).start();
        assertThat(allHandled.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).as("all handlers ran in time").isTrue();
        pool.stop(); // waits for in-flight jobs, so their outcomes are written when it returns

        assertThat(counting.totalExecutions()).isEqualTo(jobCount);
        assertThat(counting.distinctJobsExecuted()).isEqualTo(jobCount);
        for (long id : ids) {
            assertThat(counting.executionsOf(id)).as("executions of job %d", id).isEqualTo(1);
            assertThat(repository.findById(id).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        }
        assertThat(jobService.stats().countsByStatus().get(JobStatus.SUCCEEDED)).isEqualTo(jobCount);
    }

    @Test
    void failingJobsAreRetriedByTheWorkersUntilTheyAreDead() throws Exception {
        CountDownLatch threeAttempts = new CountDownLatch(3);
        StubHandler alwaysFails = new StubHandler("fail", job -> {
            threeAttempts.countDown();
            throw new IllegalStateException("nope");
        });
        Job job = jobService.enqueue("fail", "{}", null, 3);
        newPool(alwaysFails, 2, 1).start();

        // Each failure schedules the retry in the future of the (frozen) test clock, so move it forward
        // until the third attempt has run.
        for (int i = 0; i < 1_200 && threeAttempts.getCount() > 0; i++) {
            threeAttempts.await(50, TimeUnit.MILLISECONDS);
            clock.advance(Duration.ofMinutes(10));
        }
        assertThat(threeAttempts.getCount()).as("three attempts ran in time").isZero();
        pool.stop();

        Job stored = repository.findById(job.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo(JobStatus.DEAD);
        assertThat(stored.attempts()).isEqualTo(3);
        assertThat(alwaysFails.executionsOf(job.id())).isEqualTo(3);
    }

    @Test
    void gracefulShutdownLetsARunningJobFinish() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch mayFinish = new CountDownLatch(1);
        StubHandler blocking = new StubHandler("block", job -> {
            started.countDown();
            mayFinish.await();
        });
        Job job = jobService.enqueue("block", "{}", null, null);
        newPool(blocking, 1, 1).start();
        assertThat(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Void> stopping = CompletableFuture.runAsync(pool::stop);
        // stop() must be waiting for the job: it cannot complete while the handler is blocked.
        assertThatThrownBy(() -> stopping.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

        mayFinish.countDown();
        stopping.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(blocking.executionsOf(job.id())).isEqualTo(1);
    }

    @Test
    void shutdownHandsBackJobsOfTheBatchThatNeverStarted() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch mayFinish = new CountDownLatch(1);
        StubHandler blocking = new StubHandler("block", job -> {
            started.countDown();
            mayFinish.await();
        });
        Job first = jobService.enqueue("block", "{}", null, null);
        Job second = jobService.enqueue("block", "{}", null, null);
        Job third = jobService.enqueue("block", "{}", null, null);
        newPool(blocking, 1, 3).start(); // one worker claims all three in one batch
        assertThat(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Void> stopping = CompletableFuture.runAsync(pool::stop);
        assertThatThrownBy(() -> stopping.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
        mayFinish.countDown();
        stopping.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertThat(repository.findById(first.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        for (Job unstarted : List.of(second, third)) {
            Job stored = repository.findById(unstarted.id()).orElseThrow();
            assertThat(stored.status()).isEqualTo(JobStatus.QUEUED);
            assertThat(stored.attempts()).isZero();
            assertThat(blocking.executionsOf(unstarted.id())).isZero();
        }
    }

    @Test
    void aStoppedPoolClaimsNothingMore() {
        StubHandler handler = StubHandler.succeeding("ok");
        newPool(handler, 2, 5).start();
        pool.stop();
        assertThat(pool.isRunning()).isFalse();

        Job job = jobService.enqueue("ok", "{}", null, null);
        // No worker is running any more; the job stays queued (checked via the database, no waiting involved).
        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        assertThat(handler.totalExecutions()).isZero();
    }

    @Test
    void aDisabledPoolStartsNoThreads() {
        HandlerRegistry registry = new HandlerRegistry(List.of(StubHandler.succeeding("ok")));
        JobProcessor processor = new JobProcessor(registry, repository,
                new BackoffPolicy(TestProps.defaults(), new FixedRandom(0.0)), clock);
        var disabled = new dev.yefymovych.jobqueue.config.JobQueueProperties(false, 2, Duration.ofMillis(20), 5,
                Duration.ofMinutes(1), Duration.ofSeconds(5), Duration.ofSeconds(5),
                new dev.yefymovych.jobqueue.config.JobQueueProperties.Retry(5, Duration.ofSeconds(1), Duration.ofSeconds(5), 0.1));
        WorkerPool disabledPool = new WorkerPool(disabled, repository, processor, reaper, clock);

        disabledPool.start();

        assertThat(disabledPool.isRunning()).isFalse();
    }

    @Test
    void theReaperTimerRecoversAnAbandonedJob() throws Exception {
        // A job claimed by a "crashed" worker, lease already in the past once the clock moves on.
        Job job = jobService.enqueue("ok", "{}", null, null);
        repository.claimDue("crashed", 1, clock.instant(), Duration.ofSeconds(30));
        clock.advance(Duration.ofMinutes(1));

        CountDownLatch handled = new CountDownLatch(1);
        StubHandler handler = new StubHandler("ok", j -> handled.countDown());
        HandlerRegistry registry = new HandlerRegistry(List.of(handler));
        JobProcessor processor = new JobProcessor(registry, repository,
                new BackoffPolicy(TestProps.defaults(), new FixedRandom(0.0)), clock);
        var props = new dev.yefymovych.jobqueue.config.JobQueueProperties(true, 1, Duration.ofMillis(20), 1,
                Duration.ofMinutes(5), Duration.ofSeconds(10), Duration.ofMillis(20),
                new dev.yefymovych.jobqueue.config.JobQueueProperties.Retry(5, Duration.ofSeconds(1), Duration.ofSeconds(5), 0.1));
        pool = new WorkerPool(props, repository, processor, reaper, clock);
        pool.start();

        assertThat(handled.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).as("recovered job was executed").isTrue();
        pool.stop();
        Job stored = repository.findById(job.id()).orElseThrow();
        assertThat(stored.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(stored.attempts()).isEqualTo(2); // the crashed attempt plus the successful one
    }
}
