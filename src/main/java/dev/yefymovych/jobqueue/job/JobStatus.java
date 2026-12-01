package dev.yefymovych.jobqueue.job;

/**
 * Life cycle of a job.
 *
 * <pre>
 * QUEUED  -> RUNNING    a worker claims the job
 * RUNNING -> SUCCEEDED  the handler returned normally
 * RUNNING -> QUEUED     the handler failed (retry later) or the lease expired
 * RUNNING -> DEAD       attempts are used up, or the job type is unknown
 * DEAD    -> QUEUED     manual retry through the API
 * </pre>
 *
 * SUCCEEDED is final. The SQL statements enforce these rules with their WHERE clauses;
 * {@link #requireTransitionTo} is a second check in Java that documents the same rules.
 */
public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    DEAD;

    public boolean canTransitionTo(JobStatus next) {
        return switch (this) {
            case QUEUED -> next == RUNNING;
            case RUNNING -> next == SUCCEEDED || next == QUEUED || next == DEAD;
            case DEAD -> next == QUEUED;
            case SUCCEEDED -> false;
        };
    }

    public void requireTransitionTo(JobStatus next) {
        if (!canTransitionTo(next)) {
            throw new IllegalStateException("Illegal job status transition " + this + " -> " + next);
        }
    }
}
