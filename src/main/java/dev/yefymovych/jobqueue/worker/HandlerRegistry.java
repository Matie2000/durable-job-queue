package dev.yefymovych.jobqueue.worker;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

/** Finds the handler for a job type. Spring injects every {@link JobHandler} bean. */
@Component
public class HandlerRegistry {

    private final Map<String, JobHandler> handlersByType = new HashMap<>();

    public HandlerRegistry(List<JobHandler> handlers) {
        for (JobHandler handler : handlers) {
            JobHandler previous = handlersByType.put(handler.jobType(), handler);
            if (previous != null) {
                throw new IllegalStateException("Two handlers registered for job type '" + handler.jobType() + "'");
            }
        }
    }

    public Optional<JobHandler> find(String jobType) {
        return Optional.ofNullable(handlersByType.get(jobType));
    }
}
