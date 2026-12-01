package dev.yefymovych.jobqueue.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.job.JobRepository;
import dev.yefymovych.jobqueue.job.JobStatus;
import dev.yefymovych.jobqueue.support.ClaimScenarios;
import dev.yefymovych.jobqueue.support.MutableClock;
import dev.yefymovych.jobqueue.support.TestClockConfig;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the key scenarios against a real PostgreSQL, because SKIP LOCKED behaviour is a
 * database feature. Skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "jobqueue.enabled=false")
@Import(TestClockConfig.class)
class PostgresQueueTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JobRepository repository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MutableClock clock;

    @Test
    void everyJobIsClaimedExactlyOnceByEightConcurrentClaimers() throws Exception {
        ClaimScenarios.everyJobIsClaimedExactlyOnce(repository, jdbc, clock, 8, 200);
    }

    @Test
    void aFailedJobIsRescheduledAndClaimedAgainWhenDue() {
        jdbc.update("DELETE FROM jobs");
        Job job = repository.insert("x", "{}", clock.instant(), 3, clock.instant());
        Job claimed = repository.claimDue("w1", 1, clock.instant(), Duration.ofMinutes(1)).get(0);

        assertThat(repository.markForRetry(claimed, clock.instant().plusSeconds(30), "boom")).isTrue();
        assertThat(repository.claimDue("w1", 1, clock.instant(), Duration.ofMinutes(1))).isEmpty();

        clock.advance(Duration.ofSeconds(30));
        List<Job> again = repository.claimDue("w2", 1, clock.instant(), Duration.ofMinutes(1));
        assertThat(again).hasSize(1);
        assertThat(again.get(0).attempts()).isEqualTo(2);
        assertThat(repository.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
    }
}
