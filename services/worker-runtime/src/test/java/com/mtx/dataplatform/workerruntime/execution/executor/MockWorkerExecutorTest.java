package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockWorkerExecutorTest {

    private static final String VALID_OUTPUT = "{\"rows\":[{\"order_id\":\"ORDER-1\"}]}";

    @Test
    void returnsConfiguredSuccessWithoutPersistingOrPublishingAnything() {
        MockWorkerExecutor executor = new MockWorkerExecutor(
                "SUCCEEDED", VALID_OUTPUT, "MOCK_FAILURE", "MOCK_FAILED");

        WorkerExecutionResult result = executor.execute(context());

        assertThat(executor.taskType()).isEqualTo("PIPELINE_EXECUTION");
        assertThat(result).isEqualTo(WorkerExecutionResult.succeeded(VALID_OUTPUT));
    }

    @Test
    void blankOutputFallsBackToThePublishedWorkerOutputReadContract() throws Exception {
        assertDefaultOutputMatchesReadContract("");
        assertDefaultOutputMatchesReadContract(null);
    }

    @Test
    void returnsConfiguredFailureAsStructuredData() {
        MockWorkerExecutor executor = new MockWorkerExecutor(
                "FAILED", "unused", "MOCK_FAILURE", "MOCK_FAILED");

        assertThat(executor.execute(context()))
                .isEqualTo(WorkerExecutionResult.failed("MOCK_FAILURE", "MOCK_FAILED"));
    }

    @Test
    void rejectsInvalidModeAndInvalidResultPayloads() {
        assertThatThrownBy(() -> new MockWorkerExecutor(
                "UNKNOWN", "output", "MOCK_FAILURE", "MOCK_FAILED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_MOCK_EXECUTOR_MODE");

        assertThatThrownBy(() -> WorkerExecutionResult.succeeded(""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_EXECUTOR_SUCCESS_RESULT");
        assertThatThrownBy(() -> WorkerExecutionResult.failed("bad category", "bad code"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_EXECUTOR_FAILURE_RESULT");
    }

    @Test
    void rejectsSuccessOutputThatViolatesTheWorkerOutputContract() {
        for (String invalid : new String[]{
                "mock-executor-output", "[]", "{\"rows\":{}}", "{\"rows\":[{\"order_id\":\"\"}]}",
                "{\"rows\":[{\"order_id\":null}]}", "{\"rows\":[{}]}"
        }) {
            assertThatThrownBy(() -> new MockWorkerExecutor(
                    "SUCCEEDED", invalid, "MOCK_FAILURE", "MOCK_FAILED"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("INVALID_MOCK_EXECUTOR_OUTPUT_CONTENT: WORKER_OUTPUT_");
        }
    }

    @Test
    void doesNotValidateOutputContentWhenConfiguredToFail() {
        MockWorkerExecutor executor = new MockWorkerExecutor(
                "FAILED", "mock-executor-output", "MOCK_FAILURE", "MOCK_FAILED");

        assertThat(executor.execute(context()))
                .isEqualTo(WorkerExecutionResult.failed("MOCK_FAILURE", "MOCK_FAILED"));
    }

    @Test
    void rejectsSnapshotForAnotherTaskType() {
        MockWorkerExecutor executor = new MockWorkerExecutor(
                "SUCCEEDED", VALID_OUTPUT, "MOCK_FAILURE", "MOCK_FAILED");
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-10T00:00:00Z"), "task-1", "attempt-1", 1,
                "OTHER_TASK", "pipeline-1", "v1", List.of(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MOCK_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    @Test
    void rejectsMissingExecutionSnapshot() {
        MockWorkerExecutor executor = new MockWorkerExecutor(
                "SUCCEEDED", VALID_OUTPUT, "MOCK_FAILURE", "MOCK_FAILED");

        assertThatThrownBy(() -> executor.execute(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("EXECUTION_SNAPSHOT_REQUIRED");
    }

    private static void assertDefaultOutputMatchesReadContract(String configuredOutput) throws Exception {
        MockWorkerExecutor executor = new MockWorkerExecutor(
                "SUCCEEDED", configuredOutput, "MOCK_FAILURE", "MOCK_FAILED");

        WorkerExecutionResult result = executor.execute(context());
        JsonNode document = new ObjectMapper().readTree(result.outputContent());

        assertThat(result.outputContent()).isEqualTo(MockWorkerExecutor.DEFAULT_OUTPUT_CONTENT);
        assertThat(com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract.decode(result.outputContent())
                .rowCount()).isEqualTo(1);
        assertThat(document.path("rows").isArray()).isTrue();
        assertThat(document.path("rows")).hasSize(1);
        assertThat(document.path("rows").get(0).path("order_id").asText())
                .isEqualTo("ORDER-POC-001");
    }

    private static WorkerExecutionContext context() {
        return new WorkerExecutionContext(snapshot(), List.of());
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-10T00:00:00Z"),
                "task-1", "attempt-1", 1, "PIPELINE_EXECUTION", "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload",
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
                List.of());
    }
}
