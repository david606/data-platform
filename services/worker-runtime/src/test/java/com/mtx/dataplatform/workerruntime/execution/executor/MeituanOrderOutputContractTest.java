package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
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
 * 用<b>默认</b> {@link ObjectMapper}（与生产 {@code OdsMeituanOrderOutputTypeWriter} 一致）
 * 锁定美团 ODS 输出契约，重点是「四个可空分值字段全为 null」这一在 E2-02-02 中失败的形态。
 *
 * <p><b>为什么需要这个类</b>：既有的 {@code MeituanOrderExecutorTest} 在所有用例中都提供了
 * {@code onlinePayment} / {@code wmPoiReceiveCent} / {@code logisticsFee} /
 * {@code foodShareFeeChargeByPoi} 四个键，因此从未覆盖「四个可空字段全为 null」的情况。
 * E2-02-02 的真实回调恰好缺少这些键，暴露出该缺口。</p>
 */
class MeituanOrderOutputContractTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final MeituanOrderExecutor executor = new MeituanOrderExecutor(mapper);

    /**
     * 441 载荷，{@code poiReceiveDetail} 刻意不含任何分值键。
     *
     * <p>结果是四个 {@code *_cent} 列全为 {@code null}，同时 {@code wmAppOrderFoods}
     * 提供 4 个元素使 {@code item_count = 4}。</p>
     */
    private static String payloadWithoutAnyCentField() {
        return payloadWithPoiReceiveDetail("{ \"actOrderChargeByMt\": 0 }");
    }

    /** 四个分值键全部提供（非 NULL 场景）。 */
    private static String payloadWithAllCentFields() {
        return payloadWithPoiReceiveDetail("""
                { "onlinePayment": 1725, "wmPoiReceiveCent": 1299,
                  "logisticsFee": 370, "foodShareFeeChargeByPoi": 456 }""");
    }

    private static String payloadWithPoiReceiveDetail(String poiReceiveDetail) {
        return """
                {
                  "notifyType": "441",
                  "order_id": "9000000000000000001",
                  "fields": {
                    "order_id": "9000000000000000001",
                    "app_id": "10001",
                    "app_poi_code": "2000001",
                    "status": "2",
                    "payType": "2",
                    "total": "17.25",
                    "originalPrice": "33.45",
                    "shippingFee": "3.7",
                    "ctime": "1796539403",
                    "timestamp": "1796539415",
                    "wm_poi_name": "示例门店"
                  },
                  "structured": {
                    "poiReceiveDetail": %s,
                    "wmAppOrderFoods": [
                      {"food_name": "A"}, {"food_name": "B"}, {"food_name": "C"}, {"food_name": "D"}
                    ]
                  }
                }
                """.formatted(poiReceiveDetail);
    }

    private WorkerExecutionContext context() {
        return contextWith(payloadWithoutAnyCentField());
    }

    private WorkerExecutionContext contextWith(String payload) {
        ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot =
                new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                        1, "event-1", Instant.parse("2026-12-10T00:00:00Z"),
                        "task-1", "attempt-1", 1L, MeituanOrderExecutor.TASK_TYPE,
                        "pipeline-1", "v1",
                        List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)),
                        List.of());
        ResolvedExecutionInput input = new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, "application/json",
                payload.getBytes(StandardCharsets.UTF_8));
        return new WorkerExecutionContext(snapshot, List.of(input));
    }

    private static boolean isClaimKey(String name) {
        return "task_id".equals(name) || "attempt_id".equals(name)
                || "fencing_token".equals(name) || "claim_generation".equals(name);
    }

    private static List<String> businessColumns() {
        return OdsMeituanOrderRow.SCHEMA.columns().stream()
                .map(c -> c.name())
                .filter(n -> !isClaimKey(n))
                .toList();
    }

    @Test
    void fourNullableCentFieldsSerializeAsJsonNullAndKeepTheirKeys() throws Exception {
        WorkerExecutionResult result = executor.execute(context());
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        for (String column : List.of("online_payment_cent", "poi_receive_cent",
                "logistics_fee_cent", "platform_service_fee_cent")) {
            assertThat(row.has(column)).as("%s key must exist", column).isTrue();
            assertThat(row.get(column).isNull()).as("%s must be JSON null", column).isTrue();
        }
    }

    @Test
    void itemCountIsPresentAndNumeric() throws Exception {
        WorkerExecutionResult result = executor.execute(context());
        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);

        assertThat(row.has("item_count")).as("item_count key must exist").isTrue();
        JsonNode itemCount = row.get("item_count");
        assertThat(itemCount.isNull()).as("item_count must not be null").isFalse();
        // 契约要求所有列都是 JSON 字符串；解析器只接受 textual 值。
        assertThat(itemCount.isTextual()).as("item_count must be a JSON string").isTrue();
        assertThat(itemCount.asText()).isEqualTo("4");
    }

    // ---------- L6：四个分值列非 NULL 时也必须是 JSON 字符串 ----------

    @Test
    void nonNullCentFieldsSerializeAsJsonStringsAndParseCorrectly() throws Exception {
        WorkerExecutionResult result = executor.execute(contextWith(payloadWithAllCentFields()));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        Map<String, String> expected = Map.of(
                "online_payment_cent", "1725",
                "poi_receive_cent", "1299",
                "logistics_fee_cent", "370",
                "platform_service_fee_cent", "456");

        for (Map.Entry<String, String> entry : expected.entrySet()) {
            JsonNode node = row.get(entry.getKey());
            assertThat(node).as("%s must exist", entry.getKey()).isNotNull();
            // 关键：非 NULL 时也必须是字符串，否则生产解析器会判为字段缺失。
            assertThat(node.isTextual())
                    .as("%s must be a JSON string, not a number", entry.getKey()).isTrue();
            assertThat(node.asText()).isEqualTo(entry.getValue());
        }
    }

    @Test
    void productionParserAcceptsBothNullAndNonNullCentFields() {
        // 场景一：四个分值全为 null。
        Map<String, String> allNull = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, executor.execute(context()).outputContent(),
                OdsMeituanOrderRow.OUTPUT_TYPE, businessColumns(),
                OdsMeituanOrderRow.NULLABLE_COLUMNS, "ODS_MEITUAN_ORDER");
        for (String column : List.of("online_payment_cent", "poi_receive_cent",
                "logistics_fee_cent", "platform_service_fee_cent")) {
            assertThat(allNull.get(column)).as("%s must parse to null", column).isNull();
        }

        // 场景二：四个分值全部非 null，且解析后的数值与输入一致。
        Map<String, String> allPresent = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, executor.execute(contextWith(payloadWithAllCentFields())).outputContent(),
                OdsMeituanOrderRow.OUTPUT_TYPE, businessColumns(),
                OdsMeituanOrderRow.NULLABLE_COLUMNS, "ODS_MEITUAN_ORDER");
        assertThat(allPresent.get("online_payment_cent")).isEqualTo("1725");
        assertThat(allPresent.get("poi_receive_cent")).isEqualTo("1299");
        assertThat(allPresent.get("logistics_fee_cent")).isEqualTo("370");
        assertThat(allPresent.get("platform_service_fee_cent")).isEqualTo("456");
    }

    @Test
    void rowCarriesEveryBusinessColumnInDeclaredOrder() throws Exception {
        WorkerExecutionResult result = executor.execute(context());
        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);

        List<String> actual = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> it = row.fields();
        it.forEachRemaining(e -> actual.add(e.getKey()));

        assertThat(actual).containsExactlyElementsOf(businessColumns());
    }

    @Test
    void productionParserAcceptsTheOutput() {
        WorkerExecutionResult result = executor.execute(context());

        Map<String, String> parsed = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, result.outputContent(), OdsMeituanOrderRow.OUTPUT_TYPE,
                businessColumns(), OdsMeituanOrderRow.NULLABLE_COLUMNS, "ODS_MEITUAN_ORDER");

        assertThat(parsed).containsKeys("item_count", "online_payment_cent");
        assertThat(parsed.get("online_payment_cent")).isNull();
        assertThat(parsed.get("item_count")).isEqualTo("4");
    }
}
