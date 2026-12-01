package dev.yefymovych.jobqueue.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.support.AbstractQueueTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class JobApiTest extends AbstractQueueTest {

    @Autowired
    private MockMvc mvc;

    private static final String JSON = MediaType.APPLICATION_JSON_VALUE;
    private static final String PROBLEM = "application/problem+json";

    private long createJob(String body) throws Exception {
        String response = mvc.perform(post("/api/jobs").contentType(JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(response.replaceAll(".*\"id\":(\\d+).*", "$1"));
    }

    // ------------------------------------------------------------ POST /api/jobs

    @Test
    void createReturns201WithLocationAndTheStoredJob() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON)
                        .content("{\"type\":\"log.message\",\"payload\":{\"message\":\"hi\"}}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/jobs/")))
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.type").value("log.message"))
                .andExpect(jsonPath("$.payload.message").value("hi"))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.attempts").value(0))
                .andExpect(jsonPath("$.maxAttempts").value(5))
                .andExpect(jsonPath("$.runAt").value("2026-01-01T12:00:00Z"));
    }

    @Test
    void createAcceptsRunAtAndMaxAttempts() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON)
                        .content("{\"type\":\"flaky\",\"runAt\":\"2026-02-01T08:30:00Z\",\"maxAttempts\":2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.runAt").value("2026-02-01T08:30:00Z"))
                .andExpect(jsonPath("$.maxAttempts").value(2))
                .andExpect(jsonPath("$.payload").isMap());
    }

    @Test
    void createWithoutTypeIsRejectedWithProblemDetails() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON).content("{\"payload\":{}}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").value("Validation failed"))
                .andExpect(jsonPath("$.errors.type").exists());
    }

    @Test
    void createWithBlankTypeIsRejected() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON).content("{\"type\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.type").exists());
    }

    @Test
    void createWithTooManyAttemptsIsRejected() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON).content("{\"type\":\"x\",\"maxAttempts\":21}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.maxAttempts").exists());
        mvc.perform(post("/api/jobs").contentType(JSON).content("{\"type\":\"x\",\"maxAttempts\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createWithMalformedJsonIsRejectedAsProblemDetails() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void createWithInvalidRunAtIsRejected() throws Exception {
        mvc.perform(post("/api/jobs").contentType(JSON).content("{\"type\":\"x\",\"runAt\":\"tomorrow\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createWithOversizedPayloadIsRejected() throws Exception {
        String big = "x".repeat(10_001);
        mvc.perform(post("/api/jobs").contentType(JSON)
                        .content("{\"type\":\"x\",\"payload\":{\"text\":\"" + big + "\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.title").value("Invalid job"));
    }

    // ------------------------------------------------------------ GET /api/jobs/{id}

    @Test
    void getReturnsTheJob() throws Exception {
        long id = createJob("{\"type\":\"slow\",\"payload\":{\"millis\":10}}");
        mvc.perform(get("/api/jobs/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.payload.millis").value(10))
                .andExpect(jsonPath("$.lockedBy").doesNotExist());
    }

    @Test
    void getUnknownJobIs404ProblemDetails() throws Exception {
        mvc.perform(get("/api/jobs/{id}", 424242))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Job 424242 does not exist"));
    }

    @Test
    void getWithNonNumericIdIs400() throws Exception {
        mvc.perform(get("/api/jobs/abc")).andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    // ------------------------------------------------------------ GET /api/jobs

    @Test
    void listIsNewestFirstAndPaged() throws Exception {
        long first = createJob("{\"type\":\"a\"}");
        clock.advance(Duration.ofSeconds(1));
        long second = createJob("{\"type\":\"b\"}");
        clock.advance(Duration.ofSeconds(1));
        long third = createJob("{\"type\":\"a\"}");

        mvc.perform(get("/api/jobs").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(third))
                .andExpect(jsonPath("$.items[1].id").value(second))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalItems").value(3));

        mvc.perform(get("/api/jobs").param("size", "2").param("page", "1"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(first));
    }

    @Test
    void listFiltersByTypeAndStatus() throws Exception {
        createJob("{\"type\":\"a\"}");
        createJob("{\"type\":\"b\"}");
        mvc.perform(get("/api/jobs").param("type", "b"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].type").value("b"))
                .andExpect(jsonPath("$.totalItems").value(1));
        mvc.perform(get("/api/jobs").param("status", "DEAD"))
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.totalItems").value(0));
        mvc.perform(get("/api/jobs").param("status", "QUEUED"))
                .andExpect(jsonPath("$.totalItems").value(2));
    }

    @Test
    void listWithUnknownStatusIs400() throws Exception {
        mvc.perform(get("/api/jobs").param("status", "PAUSED"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void listWithInvalidPagingIs400() throws Exception {
        mvc.perform(get("/api/jobs").param("size", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/jobs").param("size", "101")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/jobs").param("page", "-1")).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------ POST /api/jobs/{id}/retry

    @Test
    void retryOfADeadJobRequeuesIt() throws Exception {
        long id = createJob("{\"type\":\"x\",\"maxAttempts\":1}");
        Job claimed = repository.claimDue("w", 1, clock.instant(), Duration.ofMinutes(1)).get(0);
        repository.markDead(claimed, "gave up", clock.instant());

        mvc.perform(post("/api/jobs/{id}/retry", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.attempts").value(0))
                .andExpect(jsonPath("$.finishedAt").doesNotExist());
    }

    @Test
    void retryOfAQueuedJobIs409ProblemDetails() throws Exception {
        long id = createJob("{\"type\":\"x\"}");
        mvc.perform(post("/api/jobs/{id}/retry", id))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value(containsString("only DEAD jobs")));
    }

    @Test
    void retryOfAnUnknownJobIs404() throws Exception {
        mvc.perform(post("/api/jobs/{id}/retry", 777)).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------ GET /api/stats

    @Test
    void statsShowCountsPerStatusAndOldestQueuedAge() throws Exception {
        createJob("{\"type\":\"x\"}");
        clock.advance(Duration.ofSeconds(42));
        mvc.perform(get("/api/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.countsByStatus.QUEUED").value(1))
                .andExpect(jsonPath("$.countsByStatus.RUNNING").value(0))
                .andExpect(jsonPath("$.countsByStatus.SUCCEEDED").value(0))
                .andExpect(jsonPath("$.countsByStatus.DEAD").value(0))
                .andExpect(jsonPath("$.oldestQueuedAgeSeconds").value(42));
    }

    @Test
    void statsOfAnEmptyQueueHaveNullAge() throws Exception {
        mvc.perform(get("/api/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.oldestQueuedAgeSeconds").doesNotExist());
    }
}
