package dev.yefymovych.jobqueue.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobRepository;

import org.springframework.jdbc.core.JdbcTemplate;

/** Scenarios shared by the H2 test and the PostgreSQL (Testcontainers) test. */
public final class ClaimScenarios {

    private ClaimScenarios() {
    }

    /**
     * {@code claimers} threads start together on a latch and claim in batches until nothing
     * is left. Afterwards every one of the {@code jobCount} jobs must have been claimed
     * exactly once: no duplicates, none lost.
     */
    public static void everyJobIsClaimedExactlyOnce(JobRepository repository, JdbcTemplate jdbc, Clock clock,
                                                    int claimers, int jobCount) throws Exception {
        jdbc.update("DELETE FROM jobs");
        List<Long> enqueued = new ArrayList<>();
        for (int i = 0; i < jobCount; i++) {
            enqueued.add(repository.insert("ok", "{}", clock.instant(), 3, clock.instant()).id());
        }

        ConcurrentLinkedQueue<Long> claimedIds = new ConcurrentLinkedQueue<>();
        CountDownLatch startTogether = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(claimers);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < claimers; c++) {
                String worker = "claimer-" + c;
                futures.add(pool.submit(() -> {
                    startTogether.await();
                    while (true) {
                        List<Job> batch = repository.claimDue(worker, 7, clock.instant(), Duration.ofMinutes(5));
                        if (batch.isEmpty()) {
                            return null;
                        }
                        batch.forEach(job -> claimedIds.add(job.id()));
                    }
                }));
            }
            startTogether.countDown();
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS); // rethrows any failure of a claimer
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(claimedIds).hasSize(jobCount); // no duplicates and not too few
        assertThat(claimedIds).doesNotHaveDuplicates();
        assertThat(claimedIds).containsExactlyInAnyOrderElementsOf(enqueued); // none lost
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM jobs WHERE status = 'RUNNING' AND attempts = 1", Integer.class))
                .isEqualTo(jobCount);
    }
}
