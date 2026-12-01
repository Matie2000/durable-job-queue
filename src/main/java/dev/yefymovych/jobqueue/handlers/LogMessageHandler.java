package dev.yefymovych.jobqueue.handlers;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.worker.JobHandler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Demo handler that always succeeds. Payload: {@code {"message": "hello"}}. Logging twice is harmless. */
@Component
public class LogMessageHandler implements JobHandler {

    public static final String TYPE = "log.message";
    private static final Logger log = LoggerFactory.getLogger(LogMessageHandler.class);

    private final JsonMapper jsonMapper;

    public LogMessageHandler(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public String jobType() {
        return TYPE;
    }

    @Override
    public void handle(Job job) {
        String message = jsonMapper.readTree(job.payload()).path("message").asString("(no message)");
        log.info("log.message job {}: {}", job.id(), message);
    }
}
