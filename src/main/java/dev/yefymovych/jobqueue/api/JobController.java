package dev.yefymovych.jobqueue.api;

import java.net.URI;
import java.util.List;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobService;
import dev.yefymovych.jobqueue.job.JobStatus;
import dev.yefymovych.jobqueue.job.QueueStats;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP contract. No logic here: it translates between JSON and {@link JobService}. */
@RestController
@RequestMapping("/api")
public class JobController {

    private final JobService jobService;
    private final JsonMapper jsonMapper;

    public JobController(JobService jobService, JsonMapper jsonMapper) {
        this.jobService = jobService;
        this.jsonMapper = jsonMapper;
    }

    @PostMapping("/jobs")
    public ResponseEntity<JobResponse> create(@Valid @RequestBody CreateJobRequest request) {
        String payloadJson = request.payload() == null ? "{}" : jsonMapper.writeValueAsString(request.payload());
        Job job = jobService.enqueue(request.type(), payloadJson, request.runAt(), request.maxAttempts());
        return ResponseEntity.created(URI.create("/api/jobs/" + job.id())).body(toResponse(job));
    }

    @GetMapping("/jobs/{id}")
    public JobResponse get(@PathVariable long id) {
        return toResponse(jobService.get(id));
    }

    @GetMapping("/jobs")
    public PageResponse<JobResponse> list(
            @RequestParam(required = false) JobStatus status,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        List<JobResponse> items = jobService.list(status, type, page, size).stream().map(this::toResponse).toList();
        return new PageResponse<>(items, page, size, jobService.count(status, type));
    }

    @PostMapping("/jobs/{id}/retry")
    public JobResponse retry(@PathVariable long id) {
        return toResponse(jobService.retry(id));
    }

    @GetMapping("/stats")
    public QueueStats stats() {
        return jobService.stats();
    }

    private JobResponse toResponse(Job job) {
        return JobResponse.from(job, jsonMapper);
    }
}
