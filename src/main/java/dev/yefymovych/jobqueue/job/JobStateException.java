package dev.yefymovych.jobqueue.job;

/** The job is in a state that does not allow the requested action. Mapped to HTTP 409. */
public class JobStateException extends RuntimeException {

    public JobStateException(String message) {
        super(message);
    }
}
