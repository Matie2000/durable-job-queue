package dev.yefymovych.jobqueue.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class JobStatusTest {

    /** The complete list of allowed transitions; everything else must be forbidden. */
    private static final Map<JobStatus, Set<JobStatus>> ALLOWED = Map.of(
            JobStatus.QUEUED, Set.of(JobStatus.RUNNING),
            JobStatus.RUNNING, Set.of(JobStatus.SUCCEEDED, JobStatus.QUEUED, JobStatus.DEAD),
            JobStatus.DEAD, Set.of(JobStatus.QUEUED),
            JobStatus.SUCCEEDED, Set.of());

    @Test
    void allowedTransitionsAreAllowed() {
        ALLOWED.forEach((from, targets) -> targets.forEach(to -> {
            assertThat(from.canTransitionTo(to)).as("%s -> %s", from, to).isTrue();
            from.requireTransitionTo(to); // must not throw
        }));
    }

    @Test
    void everyOtherTransitionIsForbidden() {
        for (JobStatus from : JobStatus.values()) {
            for (JobStatus to : JobStatus.values()) {
                if (!ALLOWED.get(from).contains(to)) {
                    assertThat(from.canTransitionTo(to)).as("%s -> %s", from, to).isFalse();
                }
            }
        }
    }

    @Test
    void succeededIsFinal() {
        for (JobStatus next : JobStatus.values()) {
            assertThat(JobStatus.SUCCEEDED.canTransitionTo(next)).isFalse();
        }
    }

    @Test
    void requireTransitionThrowsForForbiddenTransition() {
        assertThatThrownBy(() -> JobStatus.SUCCEEDED.requireTransitionTo(JobStatus.QUEUED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SUCCEEDED")
                .hasMessageContaining("QUEUED");
    }
}
