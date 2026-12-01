package dev.yefymovych.jobqueue.job;

import dev.yefymovych.jobqueue.support.AbstractQueueTest;
import dev.yefymovych.jobqueue.support.ClaimScenarios;

import org.junit.jupiter.api.Test;

/** Many claimers against one table: the guarantee "no double claiming". */
class ClaimConcurrencyTest extends AbstractQueueTest {

    @Test
    void eightClaimersTakeEvery200JobsExactlyOnce() throws Exception {
        ClaimScenarios.everyJobIsClaimedExactlyOnce(repository, jdbc, clock, 8, 200);
    }
}
