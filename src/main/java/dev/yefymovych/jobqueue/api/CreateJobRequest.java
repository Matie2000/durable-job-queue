package dev.yefymovych.jobqueue.api;

import java.time.Instant;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

/**
 * Body of {@code POST /api/jobs}.
 *
 * @param type        handler selector, required
 * @param payload     any JSON value, defaults to an empty object
 * @param runAt       optional earliest start time, ISO-8601
 * @param maxAttempts optional, 1 to 20
 */
public record CreateJobRequest(
        @NotBlank @Size(max = 100) String type,
        JsonNode payload,
        Instant runAt,
        @Min(1) @Max(20) Integer maxAttempts) {
}
