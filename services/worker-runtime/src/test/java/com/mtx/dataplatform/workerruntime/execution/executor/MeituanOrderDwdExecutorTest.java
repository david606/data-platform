package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MeituanOrderDwdExecutor} 的转换契约测试。
 *
 * <p>输入是 {@code OdsRowInputResolver} 产出的 ODS 行 JSON（与真实读取器同一格式），
 * 输出必须能被生产解析器 {@link ClaimOutputContentParser} 接受。</p>
 *
 * <p><b>关键覆盖</b>：</p>
 * <ul>
 *   <li>{@code raw_status=2} → {@code order_status=UNVERIFIED} + {@code status_mapping_evidence=CONFLICT}，
 *       不得被猜成 {@code PENDING_ACCEPTANCE}；</li>
 *   <li>4 个可空分值字段为 null 时保留键且为 JSON null，不变成 0；</li>
 *   <li>{@code item_count} 以字符串输出；</li>
 *   <li>来源追溯字段（{@code source_task_id}/{@code source_attempt_id}/{@code source_raw_payload_sha256}）正确透传。</li>
 * </ul>
 */
class MeituanOrderDwdExecutorTest {

    private static final String INPUT_REF =
            "ods-row://ods_meituan_order/source-task-1/source-attempt-1/1/1";
    private static final String INPUT_VERSION = "b".repeat(64);
    private static final String SOURCE_DIGEST = "c".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final MeituanOrderDwdExecutor executor = new MeituanOrderDwdExecutor(mapper);

    /** 与 OdsRowReader 输出格式一致的 ODS 行 JSON。 */
    private static String odsRow(String rawStatus, String onlineCent) {
        return """
                {"task_id":"source-task-1","attempt_id":"source-attempt-1",
                 "fencing_token":1,"claim_generation":1,
                 "callback_type":"441","order_id":"ORDER-DWD-1","source_app_id":"10001",
                 "poi_code":"2000001","poi_name":"示例门店",
                 "raw_status":"%s","raw_pay_type":"2",
                 "total_amount_yuan":"123.45","original_amount_yuan":"150.00","shipping_fee_yuan":"5.50",
                 "online_payment_cent":%s,"poi_receive_cent":null,
                 "logistics_fee_cent":null,"platform_service_fee_cent":null,
                 "item_count":5,
                 "order_created_at":"2026-12-23T03:26:21Z","source_event_at":"2026-12-23T03:28:21Z",
                 "source_updated_at":"2026-12-23T03:28:21Z",
                 "input_ref":"ingestion-record/e078d511-05a2-47ea-bdc6-1e2e049dbbdc/raw-payload",
                 "input_version":"v1","input_content_type":"application/json",
                 "raw_payload_sha256":"%s"}
                """.formatted(rawStatus, onlineCent, SOURCE_DIGEST);
    }

    private WorkerExecutionContext context(String content) {
        ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot =
                new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                        1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                        "dwd-task-1", "dwd-attempt-1", 1L, MeituanOrderDwdExecutor.TASK_TYPE,
                        "pipeline-1", "v1",
                        List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)),
                        List.of());
        ResolvedExecutionInput input = new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, "application/json",
                content.getBytes(StandardCharsets.UTF_8));
        return new WorkerExecutionContext(snapshot, List.of(input));
    }

    private JsonNode rowOf(WorkerExecutionResult result) throws Exception {
        assertThat(result.outcome())
                .as("executor failed with: %s", result.safeErrorCode())
                .isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        return mapper.readTree(result.outputContent()).path("rows").get(0);
    }

    private static boolean isClaimKey(String name) {
        return "task_id".equals(name) || "attempt_id".equals(name)
                || "fencing_token".equals(name) || "claim_generation".equals(name);
    }

    private static List<String> businessColumns() {
        return DwdMeituanOrderRow.SCHEMA.columns().stream()
                .map(c -> c.name())
                .filter(n -> !isClaimKey(n))
                .toList();
    }

    // ---------- 1. 基本转换：订单号 / 金额 / 数量与 ODS 一致 ----------

    @Test
    void passesOrderIdAmountsAndItemCountThroughUnchanged() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4", "12345"))));

        assertThat(row.get("order_id").asText()).isEqualTo("ORDER-DWD-1");
        assertThat(row.get("total_amount_yuan").asText()).isEqualTo("123.45");
        assertThat(row.get("original_amount_yuan").asText()).isEqualTo("150.00");
        assertThat(row.get("shipping_fee_yuan").asText()).isEqualTo("5.50");
        assertThat(row.get("item_count").asText()).isEqualTo("5");
    }

    // ---------- 2. 状态：原文保留 + 标准化 + 证据等级 ----------

    @Test
    void keepsRawStatusAndExposesNormalizedStatusWithEvidence() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4", "12345"))));

        assertThat(row.get("raw_status").asText()).isEqualTo("4");
        assertThat(row.get("order_status").asText()).isEqualTo("ACCEPTED");
        assertThat(row.get("status_mapping_evidence").asText()).isEqualTo("VERIFIED_OFFICIAL");
    }

    @Test
    void conflictingStatusTwoIsNeverGuessedAsPendingAcceptance() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("2", "12345"))));

        assertThat(row.get("raw_status").asText()).isEqualTo("2");
        assertThat(row.get("order_status").asText()).isEqualTo("UNVERIFIED");
        assertThat(row.get("status_mapping_evidence").asText()).isEqualTo("CONFLICT");
        // 明确禁止：不得把未验证推断写成业务事实。
        assertThat(row.get("order_status").asText()).isNotEqualTo("PENDING_ACCEPTANCE");
    }

    // ---------- 3. NULL 不被转换成 0 ----------

    @Test
    void nullCentFieldsStayNullInsteadOfBecomingZero() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4", "null"))));

        for (String column : List.of("online_payment_cent", "poi_receive_cent",
                "logistics_fee_cent", "platform_service_fee_cent")) {
            assertThat(row.has(column)).as("%s key must exist", column).isTrue();
            assertThat(row.get(column).isNull()).as("%s must be JSON null", column).isTrue();
            assertThat(row.get(column).asText()).isNotEqualTo("0");
        }
    }

    // ---------- 4. 来源追溯字段透传 ----------

    @Test
    void carriesSourceTraceabilityFields() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4", "12345"))));

        assertThat(row.get("source_task_id").asText()).isEqualTo("source-task-1");
        assertThat(row.get("source_attempt_id").asText()).isEqualTo("source-attempt-1");
        assertThat(row.get("source_raw_payload_sha256").asText()).isEqualTo(SOURCE_DIGEST);
    }

    // ---------- 5. 输出可被生产解析器接受 ----------

    @Test
    void outputIsAcceptedByTheProductionParser() {
        WorkerExecutionResult result = executor.execute(context(odsRow("4", "12345")));

        Map<String, String> parsed = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, result.outputContent(), DwdMeituanOrderRow.OUTPUT_TYPE,
                businessColumns(), DwdMeituanOrderRow.NULLABLE_COLUMNS, "DWD_MEITUAN_ORDER");

        assertThat(parsed).containsKeys("order_id", "item_count", "status_mapping_evidence");
        assertThat(parsed.get("item_count")).isEqualTo("5");
        // 该用例输入 online_payment_cent=12345（非 null），因此解析结果应为字符串 "12345"。
        assertThat(parsed.get("online_payment_cent")).isEqualTo("12345");
        // 其余三个分值列为 null，必须解析为 null 而不是 "0"。
        assertThat(parsed.get("poi_receive_cent")).isNull();
    }

    // ---------- 6. 行对象包含全部 22 个业务列 ----------

    @Test
    void rowCarriesEveryBusinessColumnInDeclaredOrder() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4", "12345"))));

        List<String> actual = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> it = row.fields();
        it.forEachRemaining(e -> actual.add(e.getKey()));

        assertThat(actual).containsExactlyElementsOf(businessColumns());
    }

    // ---------- 7. 输入缺失必填字段 → 明确失败，不产出伪造行 ----------

    @Test
    void missingRequiredFieldFailsWithStableCode() {
        String missingOrderId = odsRow("4", "12345").replace("\"ORDER-DWD-1\"", "null");

        WorkerExecutionResult result = executor.execute(context(missingOrderId));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).contains("FIELD_REQUIRED");
    }

    // ---------- 8. 任务类型不匹配 → 直接拒绝 ----------

    @Test
    void rejectsMismatchedTaskType() {
        ExecutionRegistrationSnapshotLoader.ExecutionSnapshot wrongType =
                new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                        1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                        "t", "a", 1L, "SOMETHING_ELSE", "p", "v1",
                        List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)), List.of());
        WorkerExecutionContext ctx = new WorkerExecutionContext(wrongType, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json",
                        odsRow("4", "12345").getBytes(StandardCharsets.UTF_8))));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> executor.execute(ctx))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TASK_TYPE_MISMATCH");
    }
}
