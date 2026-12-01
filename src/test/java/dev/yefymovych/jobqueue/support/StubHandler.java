package dev.yefymovych.jobqueue.support;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.worker.JobHandler;

/** A handler for tests: counts executions per job id and optionally runs extra behaviour. */
public final class StubHandler implements JobHandler {

    /** Extra behaviour; may throw. */
    public interface Action {
        void run(Job job) throws Exception;
    }

    private final String type;
    private final Action action;
    private final ConcurrentHashMap<Long, AtomicInteger> executions = new ConcurrentHashMap<>();

    public StubHandler(String type, Action action) {
        this.type = type;
        this.action = action;
    }

    public static StubHandler succeeding(String type) {
        return new StubHandler(type, job -> { });
    }

    public static StubHandler failing(String type, String message) {
        return new StubHandler(type, job -> {
            throw new IllegalStateException(message);
        });
    }

    @Override
    public String jobType() {
        return type;
    }

    @Override
    public void handle(Job job) throws Exception {
        executions.computeIfAbsent(job.id(), id -> new AtomicInteger()).incrementAndGet();
        action.run(job);
    }

    public int executionsOf(long jobId) {
        AtomicInteger count = executions.get(jobId);
        return count == null ? 0 : count.get();
    }

    public int distinctJobsExecuted() {
        return executions.size();
    }

    public int totalExecutions() {
        return executions.values().stream().mapToInt(AtomicInteger::get).sum();
    }
}
