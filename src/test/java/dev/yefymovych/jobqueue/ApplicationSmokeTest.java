package dev.yefymovych.jobqueue;

import static org.assertj.core.api.Assertions.assertThat;

import dev.yefymovych.jobqueue.config.JobQueueProperties;
import dev.yefymovych.jobqueue.support.AbstractQueueTest;
import dev.yefymovych.jobqueue.worker.HandlerRegistry;
import dev.yefymovych.jobqueue.worker.WorkerPool;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

@AutoConfigureMockMvc
class ApplicationSmokeTest extends AbstractQueueTest {

    @Autowired
    private HandlerRegistry registry;
    @Autowired
    private WorkerPool workerPool;
    @Autowired
    private JobQueueProperties properties;
    @Autowired
    private MockMvc mvc;

    @Test
    void flywayCreatedTheJobsTable() {
        Integer columns = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE LOWER(table_name) = 'jobs'", Integer.class);
        assertThat(columns).isEqualTo(12);
    }

    @Test
    void allDemoHandlersAreRegistered() {
        assertThat(registry.find("log.message")).isPresent();
        assertThat(registry.find("flaky")).isPresent();
        assertThat(registry.find("slow")).isPresent();
        assertThat(registry.find("counter.increment")).isPresent();
    }

    @Test
    void thePoolCanBeSwitchedOffByProperty() {
        assertThat(properties.enabled()).isFalse();
        assertThat(workerPool.isRunning()).isFalse();
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        mvc.perform(MockMvcRequestBuilders.get("/actuator/health"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.status").value("UP"));
    }
}
