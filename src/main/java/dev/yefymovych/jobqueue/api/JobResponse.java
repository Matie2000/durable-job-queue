package dev.yefymovych.jobqueue.api;

import java.time.Instant;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A job as the API shows it. The payload is returned as JSON, not as an escaped string. */
public record JobResponse(
        long id,
        String type,
        JsonNode payload,
        JobStatus status,
        int attempts,
        int maxAttempts,
        Instant runAt,
        String lockedBy,
        Instant lockedUntil,
        String lastError,
        Instant createdAt,
        Instant finishedAt) {

    static JobResponse from(Job job, JsonMapper jsonMapper) {
        return new JobResponse(job.id(), job.type(), jsonMapper.readTree(job.payload()), job.status(),
                job.attempts(), job.maxAttempts(), job.runAt(), job.lockedBy(), job.lockedUntil(),
                job.lastError(), job.createdAt(), job.finishedAt());
    }
}
