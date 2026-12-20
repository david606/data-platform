package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证支付观察 Executor 的输出契约与失败分类。
 *
 * <p>不接触存储、不启动 Spring：只证明「输入校验 → 输出正文」这一段符合
 * {@link OdsPaymentPocRow} 的物理行契约。</p>
 */
class PaymentObservationExecutorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final PaymentObservationExecutor executor = new PaymentObservationExecutor(mapper);

    @Test
    void shouldUseDedicatedTaskTypeInsteadOfSharedPipelineExecution() {
        // 刻意不复用 PIPELINE_EXECUTION：内置两个 Executor 已共用该类型并靠开关互斥。
        assertThat(executor.taskType()).isEqualTo("PAYMENT_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("PIPELINE_EXECUTION");
    }

    @Test
    void shouldEmitPaymentObservationContractWithNormalizedAmount() throws Exception {
        String raw = "{\"order_id\":\"ORDER-PAY-001\",\"pay_type\":\"ONLINE\",\"amount\":\"12.5\",\"currency\":\"CNY\"}";

        WorkerExecutionResult result = execute("application/json; charset=utf-8", raw);

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);
        assertThat(output.path("output_type").asText()).isEqualTo(OdsPaymentPocRow.OUTPUT_TYPE);
        assertThat(output.path("rows")).hasSize(1);
        assertThat(row.path("order_id").asText()).isEqualTo("ORDER-PAY-001");
        assertThat(row.path("pay_type").asText()).isEqualTo("ONLINE");
        // 金额被规范化为两位小数，保证同一笔观察不因报文格式差异产生不同摘要。
        assertThat(row.path("amount").asText()).isEqualTo("12.50");
        assertThat(row.path("currency").asText()).isEqualTo("CNY");
        assertThat(row.path("input_ref").asText()).isEqualTo(
                "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload");
        assertThat(row.path("input_version").asText()).isEqualTo("a".repeat(64));
        assertThat(row.path("input_content_type").asText()).isEqualTo("application/json; charset=utf-8");
        assertThat(row.path("raw_payload_sha256").asText())
                .isEqualTo(sha256(raw.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldRejectMalformedJsonAndTrailingTokens() {
        assertFailure("application/json", "{not-json", "PAYMENT_INPUT_INVALID_JSON");
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":\"1.00\",\"currency\":\"CNY\"} {}",
                "PAYMENT_INPUT_INVALID_JSON");
        assertFailure("application/json", "[]", "PAYMENT_INPUT_INVALID");
    }

    @Test
    void shouldRequireEveryDeclaredInputField() {
        assertFailure("application/json",
                "{\"pay_type\":\"ONLINE\",\"amount\":\"1.00\",\"currency\":\"CNY\"}",
                "PAYMENT_ORDER_ID_INVALID");
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"amount\":\"1.00\",\"currency\":\"CNY\"}",
                "PAYMENT_PAY_TYPE_INVALID");
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"currency\":\"CNY\"}",
                "PAYMENT_AMOUNT_INVALID");
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":\"1.00\"}",
                "PAYMENT_CURRENCY_INVALID");
    }

    @Test
    void shouldRejectNonTextualAmountBecausePrecisionMustNotBeInferred() {
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":12.50,\"currency\":\"CNY\"}",
                "PAYMENT_AMOUNT_INVALID");
    }

    @Test
    void shouldSurfaceAmountValidationCodeFromSharedContractRule() {
        // 金额规则由契约单点定义；Executor 原样暴露错误码，便于定位是输入问题而非系统故障。
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":\"-1.00\",\"currency\":\"CNY\"}",
                "ODS_PAYMENT_AMOUNT_NEGATIVE");
        assertFailure("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":\"1.005\",\"currency\":\"CNY\"}",
                "ODS_PAYMENT_AMOUNT_SCALE_EXCEEDED");
    }

    @Test
    void shouldRejectNonJsonContentType() {
        assertThat(execute("text/plain",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":\"1.00\",\"currency\":\"CNY\"}"))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "PAYMENT_INPUT_UNSUPPORTED_CONTENT_TYPE"));
    }

    @Test
    void shouldRequireExactlyOneResolvedInput() {
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(), List.of())))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "PAYMENT_INPUT_REFERENCE_COUNT_INVALID"));

        ResolvedExecutionInput input = input("application/json",
                "{\"order_id\":\"O\",\"pay_type\":\"ONLINE\",\"amount\":\"1.00\",\"currency\":\"CNY\"}");
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(), List.of(input, input))))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "PAYMENT_INPUT_REFERENCE_COUNT_INVALID"));
    }

    @Test
    void shouldRejectAnotherTaskTypeAndMissingContextAsProgrammingErrors() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-10T00:00:00Z"), "task-1", "attempt-1", 1,
                "PIPELINE_EXECUTION", "pipeline-1", "v1", List.of(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PAYMENT_EXECUTOR_TASK_TYPE_MISMATCH");
        assertThatThrownBy(() -> executor.execute(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("EXECUTION_SNAPSHOT_REQUIRED");
    }

    private void assertFailure(String contentType, String json, String code) {
        assertThat(execute(contentType, json))
                .isEqualTo(WorkerExecutionResult.failed("INPUT_VALIDATION", code));
    }

    private WorkerExecutionResult execute(String contentType, String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(input(contentType, json))));
    }

    private static ResolvedExecutionInput input(String contentType, String json) {
        return new ResolvedExecutionInput(
                "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload",
                "a".repeat(64), contentType, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-10T00:00:00Z"),
                "task-1", "attempt-1", 1, PaymentObservationExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload",
                        "a".repeat(64))), List.of());
    }
}
