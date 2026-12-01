package dev.yefymovych.jobqueue.handlers;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.worker.JobHandler;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Demo handler that sleeps for {@code {"millis": 3000}}, at most one minute. Useful for watching RUNNING jobs and shutdown. */
@Component
public class SlowHandler implements JobHandler {

    public static final String TYPE = "slow";
    static final long MAX_MILLIS = 60_000;

    private final JsonMapper jsonMapper;

    public SlowHandler(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public String jobType() {
        return TYPE;
    }

    @Override
    public void handle(Job job) throws InterruptedException {
        long millis = jsonMapper.readTree(job.payload()).path("millis").asLong(1_000);
        if (millis < 0 || millis > MAX_MILLIS) {
            throw new IllegalArgumentException("millis must be between 0 and " + MAX_MILLIS);
        }
        Thread.sleep(millis);
    }
}
