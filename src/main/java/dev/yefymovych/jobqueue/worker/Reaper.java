package dev.yefymovych.jobqueue.worker;

import java.time.Clock;

import dev.yefymovych.jobqueue.job.JobRepository;
import dev.yefymovych.jobqueue.job.RecoveryResult;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Crash recovery. A worker that dies cannot report anything, so its jobs stay RUNNING.
 * Each claim carries a lease ({@code locked_until}); the reaper periodically returns jobs
 * whose lease has passed to the queue. This is what makes execution at-least-once.
 */
@Component
public class Reaper {

    private static final Logger log = LoggerFactory.getLogger(Reaper.class);

    private final JobRepository repository;
    private final Clock clock;

    public Reaper(JobRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** One pass. Called on a timer by the worker pool, and directly by tests. */
    public RecoveryResult runOnce() {
        RecoveryResult result = repository.recoverExpiredLeases(clock.instant());
        if (result.requeued() > 0 || result.dead() > 0) {
            log.warn("Reaper: {} job(s) re-queued, {} job(s) declared dead after lease expiry",
                    result.requeued(), result.dead());
        }
        return result;
    }
}
