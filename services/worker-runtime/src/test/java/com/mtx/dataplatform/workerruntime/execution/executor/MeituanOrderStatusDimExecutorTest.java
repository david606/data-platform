package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MeituanOrderStatusDimExecutor} 的转换契约测试。
 *
 * <p>输入是 {@code OdsRowInputResolver} 产出的 ODS 行 JSON（与真实读取器同一格式），
 * 输出必须能被生产解析器 {@link ClaimOutputContentParser} 接受。</p>
 *
 * <p><b>关键覆盖</b>：{@code status=2} 不得被猜成待接单且 {@code business_usable=false}；
 * 官方值 {@code business_usable=true}；布尔以字符串输出；只传播追溯字段不传播订单金额。</p>
 */
class MeituanOrderStatusDimExecutorTest {

    private static final String INPUT_REF =
            "ods-row://ods_meituan_order/source-task-1/source-attempt-1/1/1";
    private static final String INPUT_VERSION = "b".repeat(64);
    private static final String SOURCE_DIGEST = "c".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final MeituanOrderStatusDimExecutor executor = new MeituanOrderStatusDimExecutor(mapper);

    /** 与 OdsRowReader 输出格式一致的 ODS 行 JSON。 */
    private static String odsRow(String rawStatus) {
        return """
                {"task_id":"source-task-1","attempt_id":"source-attempt-1",
                 "fencing_token":1,"claim_generation":1,
                 "callback_type":"441","order_id":"ORDER-DIM-1","source_app_id":"10001",
                 "poi_code":"2000001","poi_name":"示例门店",
                 "raw_status":"%s","raw_pay_type":"2",
                 "total_amount_yuan":"123.45","original_amount_yuan":"150.00","shipping_fee_yuan":"5.50",
                 "online_payment_cent":12345,"poi_receive_cent":null,
                 "logistics_fee_cent":null,"platform_service_fee_cent":null,
                 "item_count":5,
                 "order_created_at":"2026-12-23T03:26:21Z","source_event_at":"2026-12-23T03:28:21Z",
                 "source_updated_at":"2026-12-23T03:28:21Z",
                 "input_ref":"ingestion-record/e078d511-05a2-47ea-bdc6-1e2e049dbbdc/raw-payload",
                 "input_version":"v1","input_content_type":"application/json",
                 "raw_payload_sha256":"%s"}
                """.formatted(rawStatus, SOURCE_DIGEST);
    }

    private WorkerExecutionContext context(String content) {
        return context(MeituanOrderStatusDimExecutor.TASK_TYPE, content);
    }

    private WorkerExecutionContext context(String taskType, String content) {
        ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot =
                new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                        1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                        "dim-task-1", "dim-attempt-1", 1L, taskType,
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

    private static List<String> businessColumns() {
        List<String> columns = new ArrayList<>();
        for (var column : DimMeituanOrderStatusRow.SCHEMA.columns()) {
            String name = column.name();
            if (!"task_id".equals(name) && !"attempt_id".equals(name)
                    && !"fencing_token".equals(name) && !"claim_generation".equals(name)) {
                columns.add(name);
            }
        }
        return columns;
    }

    // ---------- 1. 官方状态：可用且说明为官方文字 ----------

    @Test
    void officialStatusProducesUsableDimensionRow() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4"))));

        assertThat(row.get("raw_status").asText()).isEqualTo("4");
        assertThat(row.get("order_status").asText()).isEqualTo("ACCEPTED");
        assertThat(row.get("status_mapping_evidence").asText()).isEqualTo("VERIFIED_OFFICIAL");
        assertThat(row.get("business_usable").asText()).isEqualTo("true");
        assertThat(row.get("status_description").asText()).contains("商家已接单");
    }

    // ---------- 2. status=2：不可用，且不得猜成待接单 ----------

    @Test
    void conflictingStatusTwoIsUnusableAndNeverGuessedAsPendingAcceptance() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("2"))));

        assertThat(row.get("raw_status").asText()).isEqualTo("2");
        assertThat(row.get("order_status").asText()).isEqualTo("UNVERIFIED");
        assertThat(row.get("status_mapping_evidence").asText()).isEqualTo("CONFLICT");
        assertThat(row.get("business_usable").asText()).isEqualTo("false");
        assertThat(row.get("order_status").asText()).isNotEqualTo("PENDING_ACCEPTANCE");
        assertThat(row.get("status_description").asText()).doesNotContain("待接单");
    }

    // ---------- 3. 未知状态保守处理 ----------

    @Test
    void unknownStatusIsUnusable() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("77"))));

        assertThat(row.get("order_status").asText()).isEqualTo("UNKNOWN");
        assertThat(row.get("status_mapping_evidence").asText()).isEqualTo("UNKNOWN");
        assertThat(row.get("business_usable").asText()).isEqualTo("false");
    }

    // ---------- 4. 只传播追溯字段，不传播订单事实 ----------

    @Test
    void carriesSourceTraceabilityButNoOrderFacts() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4"))));

        assertThat(row.get("source_task_id").asText()).isEqualTo("source-task-1");
        assertThat(row.get("source_attempt_id").asText()).isEqualTo("source-attempt-1");
        assertThat(row.get("source_raw_payload_sha256").asText()).isEqualTo(SOURCE_DIGEST);

        // 维度行不得携带订单号、金额或数量：那是 DWD 的职责。
        for (String forbidden : List.of("order_id", "total_amount_yuan", "item_count",
                "poi_code", "poi_name", "order_created_at")) {
            assertThat(row.has(forbidden)).as("%s must not appear in a dimension row", forbidden).isFalse();
        }
    }

    // ---------- 5. 映射规则出处与版本固定 ----------

    @Test
    void pinsSpecReferenceAndRuleVersion() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4"))));

        assertThat(row.get("spec_reference").asText()).contains("§7.3");
        assertThat(row.get("mapping_rule_version").asText()).isEqualTo("meituan-order-status/v1");
    }

    // ---------- 6. 输出可被生产解析器接受 ----------

    @Test
    void outputIsAcceptedByTheProductionParser() {
        WorkerExecutionResult result = executor.execute(context(odsRow("2")));

        Map<String, String> parsed = ClaimOutputContentParser.parseSingleRow(
                mapper, result.outputContent(), DimMeituanOrderStatusRow.OUTPUT_TYPE,
                businessColumns(), "DIM_MEITUAN_ORDER_STATUS");

        assertThat(parsed).containsKeys("raw_status", "order_status", "business_usable");
        assertThat(parsed.get("business_usable")).isEqualTo("false");
        assertThat(parsed.get("status_mapping_evidence")).isEqualTo("CONFLICT");
    }

    // ---------- 7. 行包含全部 10 个业务列且顺序一致 ----------

    @Test
    void rowCarriesEveryBusinessColumnInDeclaredOrder() throws Exception {
        JsonNode row = rowOf(executor.execute(context(odsRow("4"))));

        List<String> actual = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> it = row.fields();
        it.forEachRemaining(entry -> actual.add(entry.getKey()));

        assertThat(actual).containsExactlyElementsOf(businessColumns());
    }

    // ---------- 8. 输入缺失必填字段 → 明确失败 ----------

    @Test
    void missingRawStatusFailsWithStableCode() {
        String missing = odsRow("4").replace("\"raw_status\":\"4\"", "\"raw_status\":null");

        WorkerExecutionResult result = executor.execute(context(missing));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).contains("FIELD_REQUIRED");
    }

    // ---------- 9. 任务类型不匹配 → 直接拒绝 ----------

    @Test
    void rejectsMismatchedTaskType() {
        assertThatThrownBy(() -> executor.execute(context("SOMETHING_ELSE", odsRow("4"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TASK_TYPE_MISMATCH");
    }
}
