package dev.yefymovych.jobqueue.worker;

import dev.yefymovych.jobqueue.job.Job;

/**
 * Code that executes one kind of job.
 *
 * <p><b>Handlers must be idempotent.</b> The queue guarantees at-least-once execution:
 * if a worker crashes after the handler's side effects happened but before the result was
 * written, the job is run again. Running a handler twice for the same job must therefore
 * leave the same result as running it once. See {@code CounterIncrementHandler}.
 */
public interface JobHandler {

    /** The job type this handler is responsible for, for example {@code "log.message"}. */
    String jobType();

    /**
     * Executes the job. Returning normally means success; throwing any exception means
     * failure (the job is retried with backoff or declared dead).
     */
    void handle(Job job) throws Exception;
}
