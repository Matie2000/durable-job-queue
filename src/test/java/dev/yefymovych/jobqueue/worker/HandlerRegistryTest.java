package dev.yefymovych.jobqueue.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import dev.yefymovych.jobqueue.support.StubHandler;

import org.junit.jupiter.api.Test;

class HandlerRegistryTest {

    @Test
    void findsHandlerByType() {
        StubHandler email = StubHandler.succeeding("email.send");
        HandlerRegistry registry = new HandlerRegistry(List.of(email, StubHandler.succeeding("report.build")));
        assertThat(registry.find("email.send")).containsSame(email);
    }

    @Test
    void unknownTypeGivesEmptyResult() {
        HandlerRegistry registry = new HandlerRegistry(List.of(StubHandler.succeeding("a")));
        assertThat(registry.find("b")).isEmpty();
    }

    @Test
    void duplicateTypesAreRejectedAtStartup() {
        assertThatThrownBy(() -> new HandlerRegistry(
                List.of(StubHandler.succeeding("a"), StubHandler.succeeding("a"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'a'");
    }
}
