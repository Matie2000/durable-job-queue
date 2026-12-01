package dev.yefymovych.jobqueue.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.yefymovych.jobqueue.support.AbstractQueueTest;
import dev.yefymovych.jobqueue.support.FixedRandom;
import dev.yefymovych.jobqueue.support.StubHandler;
import dev.yefymovych.jobqueue.support.TestClockConfig;
import dev.yefymovych.jobqueue.support.TestProps;
import dev.yefymovych.jobqueue.worker.BackoffPolicy;
import dev.yefymovych.jobqueue.worker.HandlerRegistry;
import dev.yefymovych.jobqueue.worker.JobProcessor;
import dev.yefymovych.jobqueue.worker.Reaper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Drives the queue one step at a time: no worker threads, a clock the test moves by hand.
 * Backoff uses a random source that always returns 0, so retry times are exact.
 */
class QueueStepTest extends AbstractQueueTest {

    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final Instant T0 = TestClockConfig.START;

    @Autowired
    private Reaper reaper;

    private StubHandler okHandler;
    private StubHandler failHandler;
    private JobProcessor processor;

    @BeforeEach
    void setUpProcessor() {
        okHandler = StubHandler.succeeding("ok");
        failHandler = StubHandler.failing("fail", "boom");
        HandlerRegistry registry = new HandlerRegistry(List.of(okHandler, failHandler));
        BackoffPolicy backoff = new BackoffPolicy(TestProps.defaults(), new FixedRandom(0.0));
        processor = new JobProcessor(registry, repository, backoff, clock);
    }

    private Job enqueue(String type) {
        return jobService.enqueue(type, "{}", null, null);
    }

    private Job enqueue(String type, Instant runAt, Integer maxAttempts) {
        return jobService.enqueue(type, "{}", runAt, maxAttempts);
    }

    private List<Job> claim(String worker, int limit) {
        return repository.claimDue(worker, limit, clock.instant(), LEASE);
    }

    private Job reload(Job job) {
        return repository.findById(job.id()).orElseThrow();
    }

    // ------------------------------------------------------------ enqueue

    @Test
    void enqueueStoresAQueuedJobWithDefaults() {
        Job job = enqueue("ok");
        assertThat(job.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(job.attempts()).isZero();
        assertThat(job.maxAttempts()).isEqualTo(5);
        assertThat(job.runAt()).isEqualTo(T0);
        assertThat(job.createdAt()).isEqualTo(T0);
        assertThat(job.lockedBy()).isNull();
        assertThat(job.finishedAt()).isNull();
    }

    @Test
    void microsecondTimestampsRoundTripThroughTheDatabase() {
        Instant runAt = Instant.parse("2026-03-04T05:06:07.123456Z");
        Job job = enqueue("ok", runAt, 3);
        assertThat(job.runAt()).isEqualTo(runAt);
        assertThat(job.maxAttempts()).isEqualTo(3);
    }

    // ------------------------------------------------------------ claiming

    @Test
    void claimSkipsJobsThatAreNotDueYet() {
        enqueue("ok", T0.plusSeconds(30), null);
        assertThat(claim("w1", 10)).isEmpty();
    }

    @Test
    void jobBecomesClaimableWhenTheClockReachesRunAt() {
        Job later = enqueue("ok", T0.plusSeconds(30), null);
        clock.advance(Duration.ofSeconds(29));
        assertThat(claim("w1", 10)).isEmpty();
        clock.advance(Duration.ofSeconds(1));
        assertThat(claim("w1", 10)).extracting(Job::id).containsExactly(later.id());
    }

    @Test
    void dueJobsAreClaimedOldestRunAtFirstThenLowestId() {
        Job lateDue = enqueue("ok", T0.minusSeconds(10), null);
        Job earlyDueA = enqueue("ok", T0.minusSeconds(60), null);
        Job earlyDueB = enqueue("ok", T0.minusSeconds(60), null);
        assertThat(claim("w1", 10)).extracting(Job::id)
                .containsExactly(earlyDueA.id(), earlyDueB.id(), lateDue.id());
    }

    @Test
    void claimTakesAtMostTheBatchLimit() {
        for (int i = 0; i < 5; i++) {
            enqueue("ok");
        }
        assertThat(claim("w1", 2)).hasSize(2);
        assertThat(claim("w1", 10)).hasSize(3);
    }

    @Test
    void claimSetsTheLease() {
        Job job = enqueue("ok");
        Job claimed = claim("w1", 1).get(0);

        assertThat(claimed.status()).isEqualTo(JobStatus.RUNNING);
        assertThat(claimed.lockedBy()).isEqualTo("w1");
        assertThat(claimed.lockedUntil()).isEqualTo(T0.plus(LEASE));
        assertThat(claimed.attempts()).isEqualTo(1);

        Job stored = reload(job);
        assertThat(stored).isEqualTo(claimed); // what we return equals what the database holds
    }

    @Test
    void aClaimedJobIsNotClaimedAgain() {
        enqueue("ok");
        assertThat(claim("w1", 10)).hasSize(1);
        assertThat(claim("w2", 10)).isEmpty();
    }

    @Test
    void finishedJobsAreNotClaimed() {
        Job done = enqueue("ok");
        processor.process(claim("w1", 1).get(0));
        Job dead = enqueue("ok", T0, 1);
        repository.markDead(claim("w1", 1).get(0), "x", clock.instant());

        assertThat(reload(done).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(reload(dead).status()).isEqualTo(JobStatus.DEAD);
        assertThat(claim("w2", 10)).isEmpty();
    }

    // ------------------------------------------------------------ outcomes

    @Test
    void successMarksTheJobSucceededAndClearsTheLease() {
        Job job = enqueue("ok");
        processor.process(claim("w1", 1).get(0));

        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(stored.finishedAt()).isEqualTo(T0);
        assertThat(stored.lockedBy()).isNull();
        assertThat(stored.lockedUntil()).isNull();
        assertThat(okHandler.executionsOf(job.id())).isEqualTo(1);
    }

    @Test
    void firstFailureSchedulesARetryAfterTheBaseDelay() {
        Job job = enqueue("fail");
        processor.process(claim("w1", 1).get(0));

        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(stored.attempts()).isEqualTo(1);
        assertThat(stored.runAt()).isEqualTo(T0.plusSeconds(2));
        assertThat(stored.lastError()).isEqualTo("IllegalStateException: boom");
        assertThat(stored.lockedBy()).isNull();
        assertThat(stored.finishedAt()).isNull();
    }

    @Test
    void secondFailureWaitsTwiceAsLong() {
        Job job = enqueue("fail");
        processor.process(claim("w1", 1).get(0));
        clock.advance(Duration.ofSeconds(2));
        processor.process(claim("w1", 1).get(0));

        assertThat(reload(job).runAt()).isEqualTo(T0.plusSeconds(2).plusSeconds(4));
        assertThat(reload(job).attempts()).isEqualTo(2);
    }

    @Test
    void aRetriedJobWaitsUntilItsBackoffHasPassed() {
        Job job = enqueue("fail");
        processor.process(claim("w1", 1).get(0));

        clock.advance(Duration.ofSeconds(1));
        assertThat(claim("w1", 1)).isEmpty();
        clock.advance(Duration.ofSeconds(1));
        assertThat(claim("w1", 1)).extracting(Job::id).containsExactly(job.id());
    }

    @Test
    void jobBecomesDeadAfterMaxAttempts() {
        Job job = enqueue("fail", T0, 3);
        for (int attempt = 1; attempt <= 3; attempt++) {
            clock.advance(Duration.ofMinutes(10));
            processor.process(claim("w1", 1).get(0));
        }
        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.DEAD);
        assertThat(stored.attempts()).isEqualTo(3);
        assertThat(stored.lastError()).contains("boom");
        assertThat(stored.finishedAt()).isEqualTo(clock.instant());
        assertThat(failHandler.executionsOf(job.id())).isEqualTo(3);
        clock.advance(Duration.ofDays(1));
        assertThat(claim("w1", 1)).isEmpty();
    }

    @Test
    void unknownJobTypeGoesStraightToDead() {
        Job job = enqueue("no.such.type");
        processor.process(claim("w1", 1).get(0));

        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.DEAD);
        assertThat(stored.attempts()).isEqualTo(1);
        assertThat(stored.lastError()).isEqualTo("No handler registered for job type 'no.such.type'");
    }

    @Test
    void exceptionWithoutMessageStoresTheClassName() {
        StubHandler silent = new StubHandler("silent", job -> {
            throw new UnsupportedOperationException();
        });
        JobProcessor local = new JobProcessor(new HandlerRegistry(List.of(silent)), repository,
                new BackoffPolicy(TestProps.defaults(), new FixedRandom(0.0)), clock);
        Job job = enqueue("silent");
        local.process(claim("w1", 1).get(0));
        assertThat(reload(job).lastError()).isEqualTo("UnsupportedOperationException");
    }

    @Test
    void veryLongErrorMessagesAreTruncated() {
        StubHandler chatty = new StubHandler("chatty", job -> {
            throw new IllegalStateException("x".repeat(5_000));
        });
        JobProcessor local = new JobProcessor(new HandlerRegistry(List.of(chatty)), repository,
                new BackoffPolicy(TestProps.defaults(), new FixedRandom(0.0)), clock);
        Job job = enqueue("chatty");
        local.process(claim("w1", 1).get(0));
        assertThat(reload(job).lastError()).hasSize(1_000);
    }

    // ------------------------------------------------------------ stale workers and recovery

    @Test
    void aStaleWorkerCannotCompleteAJobItNoLongerOwns() {
        Job job = enqueue("ok");
        Job heldByW1 = claim("w1", 1).get(0);

        clock.advance(LEASE.plusSeconds(1)); // w1 hangs; its lease expires
        reaper.runOnce();
        Job heldByW2 = claim("w2", 1).get(0);

        assertThat(repository.markSucceeded(heldByW1, clock.instant())).isFalse();
        assertThat(reload(job).status()).isEqualTo(JobStatus.RUNNING);
        assertThat(reload(job).lockedBy()).isEqualTo("w2");

        assertThat(repository.markSucceeded(heldByW2, clock.instant())).isTrue();
        assertThat(reload(job).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void aStaleWorkerCannotReportFailureEither() {
        Job job = enqueue("ok");
        Job heldByW1 = claim("w1", 1).get(0);
        clock.advance(LEASE.plusSeconds(1));
        reaper.runOnce();
        claim("w2", 1);

        assertThat(repository.markForRetry(heldByW1, clock.instant(), "late")).isFalse();
        assertThat(repository.markDead(heldByW1, "late", clock.instant())).isFalse();
        assertThat(repository.release(heldByW1)).isFalse();
        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.RUNNING);
        assertThat(stored.lastError()).doesNotContain("late");
    }

    @Test
    void anOldAttemptByTheSameWorkerIdCannotOverwriteTheNewAttempt() {
        Job job = enqueue("ok");
        Job firstAttempt = claim("w1", 1).get(0);
        clock.advance(LEASE.plusSeconds(1));
        reaper.runOnce();
        Job secondAttempt = claim("w1", 1).get(0); // same worker id, attempt 2

        assertThat(secondAttempt.attempts()).isEqualTo(2);
        assertThat(repository.markSucceeded(firstAttempt, clock.instant())).isFalse();
        assertThat(repository.markSucceeded(secondAttempt, clock.instant())).isTrue();
        assertThat(reload(job).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void reaperRequeuesAJobWhoseLeaseExpired() {
        Job job = enqueue("ok");
        claim("crashed-worker", 1);
        clock.advance(LEASE.plusSeconds(1));

        RecoveryResult result = reaper.runOnce();

        assertThat(result).isEqualTo(new RecoveryResult(1, 0));
        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(stored.lockedBy()).isNull();
        assertThat(stored.lockedUntil()).isNull();
        assertThat(stored.attempts()).isEqualTo(1); // the lost attempt still counts
        assertThat(stored.lastError()).contains("Lease expired");
        assertThat(claim("w2", 1)).hasSize(1);
    }

    @Test
    void reaperLeavesAJobWithAValidLeaseAlone() {
        Job job = enqueue("ok");
        claim("w1", 1);
        clock.advance(LEASE.minusSeconds(1));

        assertThat(reaper.runOnce()).isEqualTo(new RecoveryResult(0, 0));
        assertThat(reload(job).status()).isEqualTo(JobStatus.RUNNING);
    }

    @Test
    void reaperDeclaresAnExpiredJobDeadWhenNoAttemptsAreLeft() {
        Job job = enqueue("ok", T0, 1);
        claim("w1", 1);
        clock.advance(LEASE.plusSeconds(1));

        assertThat(reaper.runOnce()).isEqualTo(new RecoveryResult(0, 1));
        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.DEAD);
        assertThat(stored.finishedAt()).isEqualTo(clock.instant());
        assertThat(stored.lastError()).contains("no attempts left");
    }

    @Test
    void reaperIgnoresQueuedAndFinishedJobs() {
        enqueue("ok");
        Job done = enqueue("ok");
        processor.process(claim("w1", 5).get(1));
        clock.advance(Duration.ofDays(1));
        assertThat(reaper.runOnce()).isEqualTo(new RecoveryResult(1, 0)); // only the claimed-but-unprocessed one
        assertThat(reload(done).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void releaseReturnsAClaimedJobAndRestoresTheAttempt() {
        Job job = enqueue("ok");
        Job claimed = claim("w1", 1).get(0);

        assertThat(repository.release(claimed)).isTrue();

        Job stored = reload(job);
        assertThat(stored.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(stored.attempts()).isZero();
        assertThat(stored.lockedBy()).isNull();
    }

    // ------------------------------------------------------------ manual retry

    @Test
    void manualRetryRevivesADeadJobWithAttemptsReset() {
        Job job = enqueue("fail", T0, 1);
        processor.process(claim("w1", 1).get(0));
        assertThat(reload(job).status()).isEqualTo(JobStatus.DEAD);

        clock.advance(Duration.ofMinutes(5));
        Job retried = jobService.retry(job.id());

        assertThat(retried.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(retried.attempts()).isZero();
        assertThat(retried.runAt()).isEqualTo(clock.instant());
        assertThat(retried.finishedAt()).isNull();
        assertThat(retried.lastError()).contains("boom"); // history is kept
        assertThat(claim("w1", 1)).hasSize(1);
    }

    @Test
    void retryOfAJobThatIsNotDeadIsAConflict() {
        Job queued = enqueue("ok");
        assertThatThrownBy(() -> jobService.retry(queued.id())).isInstanceOf(JobStateException.class);

        claim("w1", 1);
        assertThatThrownBy(() -> jobService.retry(queued.id()))
                .isInstanceOf(JobStateException.class).hasMessageContaining("RUNNING");

        repository.markSucceeded(reload(queued), clock.instant());
        assertThatThrownBy(() -> jobService.retry(queued.id()))
                .isInstanceOf(JobStateException.class).hasMessageContaining("SUCCEEDED");
    }

    @Test
    void retryOfAnUnknownJobIsNotFound() {
        assertThatThrownBy(() -> jobService.retry(987_654L)).isInstanceOf(JobNotFoundException.class);
    }

    // ------------------------------------------------------------ queries

    @Test
    void statsCountEveryStatusAndReportTheOldestQueuedAge() {
        enqueue("ok", T0.minusSeconds(120), null);
        enqueue("ok", T0.minusSeconds(30), null);
        Job running = enqueue("ok", T0.minusSeconds(500), null);
        Job finished = enqueue("ok", T0.minusSeconds(400), null);
        // claim the two oldest, finish one of them
        List<Job> claimed = claim("w1", 2);
        assertThat(claimed).extracting(Job::id).containsExactly(running.id(), finished.id());
        repository.markSucceeded(claimed.get(1), clock.instant());

        QueueStats stats = jobService.stats();

        assertThat(stats.countsByStatus()).containsEntry(JobStatus.QUEUED, 2L)
                .containsEntry(JobStatus.RUNNING, 1L)
                .containsEntry(JobStatus.SUCCEEDED, 1L)
                .containsEntry(JobStatus.DEAD, 0L);
        assertThat(stats.oldestQueuedAgeSeconds()).isEqualTo(120L);
    }

    @Test
    void statsOfAnEmptyQueueHaveNoAge() {
        QueueStats stats = jobService.stats();
        assertThat(stats.oldestQueuedAgeSeconds()).isNull();
        assertThat(stats.countsByStatus().values()).containsOnly(0L);
    }

    @Test
    void aQueuedJobScheduledForTheFutureHasAgeZero() {
        enqueue("ok", T0.plusSeconds(600), null);
        assertThat(jobService.stats().oldestQueuedAgeSeconds()).isZero();
    }

    @Test
    void searchFiltersByStatusAndTypeAndShowsNewestFirst() {
        Job first = enqueue("ok");
        clock.advance(Duration.ofSeconds(1));
        Job second = enqueue("fail");
        clock.advance(Duration.ofSeconds(1));
        Job third = enqueue("ok");
        repository.markSucceeded(claim("w1", 1).get(0), clock.instant()); // finishes "first" (oldest run_at)

        assertThat(jobService.list(null, null, 0, 10)).extracting(Job::id)
                .containsExactly(third.id(), second.id(), first.id());
        assertThat(jobService.list(null, "ok", 0, 10)).extracting(Job::id)
                .containsExactly(third.id(), first.id());
        assertThat(jobService.list(JobStatus.SUCCEEDED, null, 0, 10)).extracting(Job::id)
                .containsExactly(first.id());
        assertThat(jobService.list(JobStatus.QUEUED, "ok", 0, 10)).extracting(Job::id)
                .containsExactly(third.id());
        assertThat(jobService.count(null, "ok")).isEqualTo(2);
    }

    @Test
    void searchPagesThroughResults() {
        for (int i = 0; i < 5; i++) {
            enqueue("ok");
            clock.advance(Duration.ofSeconds(1));
        }
        List<Job> page0 = jobService.list(null, null, 0, 2);
        List<Job> page1 = jobService.list(null, null, 1, 2);
        List<Job> page2 = jobService.list(null, null, 2, 2);
        assertThat(page0).hasSize(2);
        assertThat(page1).hasSize(2);
        assertThat(page2).hasSize(1);
        assertThat(page0.get(1).id()).isGreaterThan(page1.get(0).id());
    }

    // ------------------------------------------------------------ database constraints

    @Test
    void databaseConstraintsRejectInconsistentRows() {
        Job job = enqueue("ok", T0, 2);
        // attempts above max_attempts
        assertThatThrownBy(() -> jdbc.update("UPDATE jobs SET attempts = 3 WHERE id = ?", job.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        // RUNNING without a lease
        assertThatThrownBy(() -> jdbc.update("UPDATE jobs SET status = 'RUNNING' WHERE id = ?", job.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        // unknown status
        assertThatThrownBy(() -> jdbc.update("UPDATE jobs SET status = 'PAUSED' WHERE id = ?", job.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        // finished without finished_at
        assertThatThrownBy(() -> jdbc.update("UPDATE jobs SET status = 'DEAD' WHERE id = ?", job.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
