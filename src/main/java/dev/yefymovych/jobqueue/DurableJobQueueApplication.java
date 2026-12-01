package dev.yefymovych.jobqueue;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Entry point. {@code @ConfigurationPropertiesScan} registers {@code JobQueueProperties}. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class DurableJobQueueApplication {

    public static void main(String[] args) {
        SpringApplication.run(DurableJobQueueApplication.class, args);
    }
}
