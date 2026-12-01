package dev.yefymovych.jobqueue.worker;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runs one claimed job and records the outcome.
 *
 * <p>This class is deliberately <b>not</b> transactional. The handler runs with no database
 * transaction open: a transaction held during user code would keep a connection and row
 * locks for as long as the handler takes (seconds, minutes, or forever if it hangs), and
 * the connection pool would run dry. The claim and each outcome are separate short
 * transactions; the lease, not a transaction, is what protects the job meanwhile.
 */
@Component
public class JobProcessor {

    private static final Logger log = LoggerFactory.getLogger(JobProcessor.class);
    private static final int MAX_ERROR_LENGTH = 1_000;

    private final HandlerRegistry registry;
    private final JobRepository repository;
    private final BackoffPolicy backoff;
    private final Clock clock;

    public JobProcessor(HandlerRegistry registry, JobRepository repository, BackoffPolicy backoff, Clock clock) {
        this.registry = registry;
        this.repository = repository;
        this.backoff = backoff;
        this.clock = clock;
    }

    /** @param job a job returned by {@link JobRepository#claimDue}, so it is RUNNING and leased */
    public void process(Job job) {
        Optional<JobHandler> handler = registry.find(job.type());
        if (handler.isEmpty()) {
            // Retrying cannot help: no handler will appear by waiting.
            String error = "No handler registered for job type '" + job.type() + "'";
            log.error("Job {} -> DEAD: {}", job.id(), error);
            report(job, repository.markDead(job, error, clock.instant()));
            return;
        }

        try {
            handler.get().handle(job);
        } catch (Exception e) {
            recordFailure(job, e);
            return;
        }
        // If this write fails (database down), the exception propagates and the lease
        // expires; the reaper then re-queues the job. That is the at-least-once case.
        boolean recorded = repository.markSucceeded(job, clock.instant());
        log.info("Job {} ({}) succeeded on attempt {}", job.id(), job.type(), job.attempts());
        report(job, recorded);
    }

    private void recordFailure(Job job, Exception failure) {
        String error = describe(failure);
        Instant now = clock.instant();
        if (job.attempts() < job.maxAttempts()) {
            Instant nextRun = now.plus(backoff.delayFor(job.attempts()));
            log.warn("Job {} ({}) failed on attempt {}/{}, retry at {}: {}",
                    job.id(), job.type(), job.attempts(), job.maxAttempts(), nextRun, error);
            report(job, repository.markForRetry(job, nextRun, error));
        } else {
            log.error("Job {} ({}) failed on its last attempt {}/{} -> DEAD: {}",
                    job.id(), job.type(), job.attempts(), job.maxAttempts(), error);
            report(job, repository.markDead(job, error, now));
        }
    }

    /** A false result means a newer owner holds the job; our result is dropped on purpose. */
    private void report(Job job, boolean recorded) {
        if (!recorded) {
            log.warn("Job {} no longer belongs to {}: its lease was taken over, result discarded",
                    job.id(), job.lockedBy());
        }
    }

    private static String describe(Exception failure) {
        String text = failure.getClass().getSimpleName()
                + (failure.getMessage() != null ? ": " + failure.getMessage() : "");
        return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
    }
}
