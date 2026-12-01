package dev.yefymovych.jobqueue.handlers;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.worker.JobHandler;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Demo handler that fails its first K attempts, K taken from the payload
 * ({@code {"failTimes": 2}}), and then succeeds. It keeps no state of its own: the job's
 * attempt counter (already incremented when the job was claimed) tells it which attempt
 * this is, so the behaviour is the same on every worker and after a restart.
 */
@Component
public class FlakyHandler implements JobHandler {

    public static final String TYPE = "flaky";

    private final JsonMapper jsonMapper;

    public FlakyHandler(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public String jobType() {
        return TYPE;
    }

    @Override
    public void handle(Job job) {
        int failTimes = jsonMapper.readTree(job.payload()).path("failTimes").asInt(1);
        if (job.attempts() <= failTimes) {
            throw new IllegalStateException("Simulated failure on attempt " + job.attempts() + " (configured to fail the first " + failTimes + ")");
        }
    }
}
