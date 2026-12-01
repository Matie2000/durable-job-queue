package dev.yefymovych.jobqueue.job;

/** The job to enqueue is not acceptable. Mapped to HTTP 400. */
public class InvalidJobException extends RuntimeException {

    public InvalidJobException(String message) {
        super(message);
    }
}
