package dev.yefymovych.jobqueue.worker;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import dev.yefymovych.jobqueue.config.JobQueueProperties;
import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * A fixed pool of worker threads plus the reaper timer.
 *
 * <p>It implements {@link SmartLifecycle}, so Spring starts it after the application is
 * ready and stops it when the context closes, before the database connection pool is
 * closed. Each worker repeats: claim a batch, run the jobs one by one, sleep if nothing
 * was due.
 *
 * <p>Graceful shutdown: {@link #stop()} first stops claiming. A job that is running is left
 * to finish (up to {@code jobqueue.shutdown-timeout}); jobs that were claimed in the same
 * batch but not started yet are handed back to the queue. If the timeout is exceeded the
 * threads are interrupted and unfinished jobs are recovered later through their lease.
 */
@Component
public class WorkerPool implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WorkerPool.class);

    private final JobQueueProperties properties;
    private final JobRepository repository;
    private final JobProcessor processor;
    private final Reaper reaper;
    private final Clock clock;

    private ExecutorService workers;
    private ScheduledExecutorService reaperTimer;
    private volatile boolean stopping = true;
    /** Counted down on stop so that idle workers wake up at once instead of finishing their sleep. */
    private volatile CountDownLatch stopSignal = new CountDownLatch(1);

    public WorkerPool(JobQueueProperties properties, JobRepository repository, JobProcessor processor,
                      Reaper reaper, Clock clock) {
        this.properties = properties;
        this.repository = repository;
        this.processor = processor;
        this.reaper = reaper;
        this.clock = clock;
    }

    @Override
    public synchronized void start() {
        if (!properties.enabled()) {
            log.info("Worker pool is disabled (jobqueue.enabled=false)");
            return;
        }
        if (workers != null) {
            return;
        }
        stopping = false;
        stopSignal = new CountDownLatch(1);
        // Worker names must be unique across processes sharing a database, because
        // locked_by is how a lease is attributed. A random prefix per start does that.
        String instanceId = UUID.randomUUID().toString().substring(0, 8);
        workers = Executors.newFixedThreadPool(properties.workerCount(), namedThreads("jobqueue-worker"));
        for (int i = 1; i <= properties.workerCount(); i++) {
            String workerId = "worker-" + instanceId + "-" + i;
            workers.submit(() -> workerLoop(workerId));
        }
        reaperTimer = Executors.newSingleThreadScheduledExecutor(namedThreads("jobqueue-reaper"));
        long intervalMillis = properties.reaperInterval().toMillis();
        reaperTimer.scheduleWithFixedDelay(this::reapSafely, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
        log.info("Worker pool started: {} workers, batch size {}, lease {}",
                properties.workerCount(), properties.batchSize(), properties.leaseDuration());
    }

    @Override
    public synchronized void stop() {
        if (workers == null) {
            return;
        }
        log.info("Worker pool stopping: no new claims, waiting up to {} for running jobs",
                properties.shutdownTimeout());
        stopping = true;
        stopSignal.countDown();
        reaperTimer.shutdownNow();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(properties.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("Running jobs did not finish in time; interrupting. Their leases will expire and the reaper will recover them.");
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
        workers = null;
        reaperTimer = null;
        log.info("Worker pool stopped");
    }

    @Override
    public synchronized boolean isRunning() {
        return workers != null && !stopping;
    }

    private void workerLoop(String workerId) {
        while (!stopping) {
            try {
                List<Job> batch = repository.claimDue(
                        workerId, properties.batchSize(), clock.instant(), properties.leaseDuration());
                if (batch.isEmpty()) {
                    pauseUntilNextPoll();
                } else {
                    runBatch(batch);
                }
            } catch (Exception e) {
                // Typically the database is unreachable. Log, wait, try again; never let the thread die.
                log.error("Worker {} failed; will retry after the poll interval", workerId, e);
                pauseUntilNextPoll();
            }
        }
    }

    /**
     * Jobs of one batch run one after another on this thread, so the lease of a late job in
     * the batch is already ticking while earlier jobs run. The lease must be longer than
     * batch-size times the longest expected job (see README, "Limitations").
     */
    private void runBatch(List<Job> batch) {
        for (int i = 0; i < batch.size(); i++) {
            if (stopping) {
                releaseUnstarted(batch.subList(i, batch.size()));
                return;
            }
            processor.process(batch.get(i));
        }
    }

    private void releaseUnstarted(List<Job> unstarted) {
        for (Job job : unstarted) {
            repository.release(job);
        }
        log.info("Released {} claimed job(s) that had not started", unstarted.size());
    }

    private void pauseUntilNextPoll() {
        try {
            stopSignal.await(properties.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void reapSafely() {
        try {
            reaper.runOnce();
        } catch (Exception e) {
            // An exception escaping a scheduled task would cancel all later runs.
            log.error("Reaper run failed", e);
        }
    }

    private static ThreadFactory namedThreads(String prefix) {
        AtomicInteger counter = new AtomicInteger(1);
        return runnable -> new Thread(runnable, prefix + "-" + counter.getAndIncrement());
    }
}
