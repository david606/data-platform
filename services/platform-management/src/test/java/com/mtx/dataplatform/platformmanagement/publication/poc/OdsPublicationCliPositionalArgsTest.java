package com.mtx.dataplatform.platformmanagement.publication.poc;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsPublicationCliPositionalArgsTest {

    private static final List<String> BASE = List.of(
            "task-1",
            "attempt-1",
            "7",
            "event-result-1",
            "a".repeat(64),
            "input://manifest",
            "b".repeat(64),
            "pipeline-1"
    );

    @Test
    void shouldAcceptEightPositionalArgsWithGeneratedIdempotencyAndCorrelation() {
        OdsPublicationCliPositionalArgs parsed = OdsPublicationCliPositionalArgs.parse(BASE);

        assertThat(parsed.idempotencyKey())
                .isEqualTo(OdsPublicationOrchestrationRequest.defaultIdempotencyKey("task-1", "attempt-1"));
        assertThat(parsed.correlationId())
                .isEqualTo(OdsPublicationOrchestrationRequest.defaultCorrelationId("task-1"));
        assertThat(parsed.pipelineId()).isEqualTo("pipeline-1");
    }

    @Test
    void shouldAcceptNinePositionalArgsWithUserIdempotencyAndGeneratedCorrelation() {
        OdsPublicationCliPositionalArgs parsed = OdsPublicationCliPositionalArgs.parse(
                concat(BASE, "custom-idempotency"));

        assertThat(parsed.idempotencyKey()).isEqualTo("custom-idempotency");
        assertThat(parsed.correlationId())
                .isEqualTo(OdsPublicationOrchestrationRequest.defaultCorrelationId("task-1"));
    }

    @Test
    void shouldAcceptTenPositionalArgsWithUserIdempotencyAndCorrelation() {
        OdsPublicationCliPositionalArgs parsed = OdsPublicationCliPositionalArgs.parse(
                concat(BASE, "custom-idempotency", "custom-correlation"));

        assertThat(parsed.idempotencyKey()).isEqualTo("custom-idempotency");
        assertThat(parsed.correlationId()).isEqualTo("custom-correlation");
    }

    @Test
    void shouldRejectFewerThanEightPositionalArgs() {
        assertThatThrownBy(() -> OdsPublicationCliPositionalArgs.parse(BASE.subList(0, 7)))
                .isInstanceOf(OdsPublicationCliPositionalArgs.CliArgumentException.class);
    }

    @SafeVarargs
    private static List<String> concat(List<String> base, String... extra) {
        var combined = new java.util.ArrayList<>(base);
        combined.addAll(List.of(extra));
        return List.copyOf(combined);
    }
}