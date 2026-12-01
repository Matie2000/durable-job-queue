package dev.yefymovych.jobqueue.support;

import dev.yefymovych.jobqueue.job.JobRepository;
import dev.yefymovych.jobqueue.job.JobService;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Base for tests that use the real database (H2) with the worker pool switched off and a
 * clock controlled by the test. All subclasses share one Spring context; every test starts
 * with an empty jobs table and the clock at {@link TestClockConfig#START}.
 */
@SpringBootTest(properties = "jobqueue.enabled=false")
@Import(TestClockConfig.class)
public abstract class AbstractQueueTest {

    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected JobRepository repository;
    @Autowired
    protected JobService jobService;
    @Autowired
    protected MutableClock clock;

    @BeforeEach
    void resetState() {
        jdbc.update("DELETE FROM jobs");
        jdbc.update("DELETE FROM demo_counter_applied");
        jdbc.update("DELETE FROM demo_counter");
        clock.set(TestClockConfig.START);
    }
}
