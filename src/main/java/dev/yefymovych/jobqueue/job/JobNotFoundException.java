package dev.yefymovych.jobqueue.job;

/** No job with the requested id exists. Mapped to HTTP 404. */
public class JobNotFoundException extends RuntimeException {

    public JobNotFoundException(long id) {
        super("Job " + id + " does not exist");
    }
}
