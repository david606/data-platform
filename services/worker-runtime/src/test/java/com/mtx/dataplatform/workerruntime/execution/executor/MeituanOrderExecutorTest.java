package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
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
 * 验证美团订单 Executor 的输出契约、回调类型边界与失败分类。
 *
 * <p>不接触存储、不启动 Spring：只证明「输入校验 → 输出正文」这一段符合
 * {@link OdsMeituanOrderRow} 的物理行契约。</p>
 *
 * <p>报文形状取自 {@code MeituanEventMapper} 的产出结构（{@code notifyType} / 根层
 * {@code order_id} / {@code fields} / {@code structured}），不是凭空构造的简化 JSON。</p>
 */
class MeituanOrderExecutorTest {

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    private static final String INPUT_VERSION = "a".repeat(64);

    private final ObjectMapper mapper = new ObjectMapper();
    private final MeituanOrderExecutor executor = new MeituanOrderExecutor(mapper);

    /** 与 441 样本一致的完整载荷。 */
    private static String orderPayload() {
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
                    "utime": "1796539411",
                    "wm_poi_name": "示例门店"
                  },
                  "structured": {
                    "poiReceiveDetail": {
                      "onlinePayment": 1725,
                      "wmPoiReceiveCent": 1299,
                      "logisticsFee": 370,
                      "foodShareFeeChargeByPoi": 456
                    },
                    "wmAppOrderFoods": [{}, {}, {}, {}]
                  }
                }
                """;
    }

    @Test
    void shouldUseDedicatedTaskTypeInsteadOfSharedPipelineExecution() {
        // 不复用 PIPELINE_EXECUTION：内置 Executor 已共用该类型并靠开关互斥。
        assertThat(executor.taskType()).isEqualTo("MEITUAN_ORDER_OBSERVATION");
        assertThat(executor.taskType()).isNotEqualTo("PIPELINE_EXECUTION");
    }

    @Test
    void shouldEmitOrderRowWithSourceFactsAndNormalizedAmounts() throws Exception {
        WorkerExecutionResult result = execute("application/json; charset=utf-8", orderPayload());

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        JsonNode output = mapper.readTree(result.outputContent());
        JsonNode row = output.path("rows").get(0);

        assertThat(output.path("output_type").asText()).isEqualTo(OdsMeituanOrderRow.OUTPUT_TYPE);
        assertThat(output.path("rows")).hasSize(1);

        assertThat(row.path("callback_type").asText()).isEqualTo("441");
        assertThat(row.path("order_id").asText()).isEqualTo("9000000000000000001");
        assertThat(row.path("source_app_id").asText()).isEqualTo("10001");
        assertThat(row.path("poi_code").asText()).isEqualTo("2000001");
        assertThat(row.path("poi_name").asText()).isEqualTo("示例门店");

        // 来源原文保留，不做语义映射（status=2 的语义仍是 UNVERIFIED）。
        assertThat(row.path("raw_status").asText()).isEqualTo("2");
        assertThat(row.path("raw_pay_type").asText()).isEqualTo("2");

        // 金额规范化为两位小数；分保持整数。
        assertThat(row.path("total_amount_yuan").asText()).isEqualTo("17.25");
        assertThat(row.path("original_amount_yuan").asText()).isEqualTo("33.45");
        assertThat(row.path("shipping_fee_yuan").asText()).isEqualTo("3.70");
        assertThat(row.path("online_payment_cent").asLong()).isEqualTo(1725L);
        assertThat(row.path("poi_receive_cent").asLong()).isEqualTo(1299L);
        assertThat(row.path("logistics_fee_cent").asLong()).isEqualTo(370L);
        assertThat(row.path("platform_service_fee_cent").asLong()).isEqualTo(456L);
        assertThat(row.path("item_count").asInt()).isEqualTo(4);

        // 时间统一为 ISO-8601 UTC。
        assertThat(row.path("order_created_at").asText()).isEqualTo("2026-12-06T06:43:23Z");
        assertThat(row.path("source_event_at").asText()).isEqualTo("2026-12-06T06:43:35Z");
        assertThat(row.path("source_updated_at").asText()).isEqualTo("2026-12-06T06:43:31Z");

        assertThat(row.path("input_ref").asText()).isEqualTo(INPUT_REF);
        assertThat(row.path("input_version").asText()).isEqualTo(INPUT_VERSION);
        assertThat(row.path("input_content_type").asText()).isEqualTo("application/json; charset=utf-8");
        assertThat(row.path("raw_payload_sha256").asText())
                .isEqualTo(sha256(orderPayload().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void shouldEmitJsonNullForMissingOptionalFactsInsteadOfZeroOrEmpty() throws Exception {
        // 去掉 poiReceiveDetail 的金额、utime 与 wm_poi_name：必须落 null，不得补 0 或空串。
        String payload = """
                {
                  "notifyType": "441",
                  "order_id": "9000000000000000001",
                  "fields": {
                    "app_id": "10001", "app_poi_code": "2000001",
                    "status": "4", "payType": "1",
                    "total": "16.17", "originalPrice": "29.37", "shippingFee": "3.8",
                    "ctime": "1796539406", "timestamp": "1796539415"
                  },
                  "structured": { "poiReceiveDetail": {} }
                }
                """;

        WorkerExecutionResult result = execute("application/json", payload);
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        JsonNode row = mapper.readTree(result.outputContent()).path("rows").get(0);
        // JSON null（isNull()），而不是 0 / ""。
        assertThat(row.path("online_payment_cent").isNull()).isTrue();
        assertThat(row.path("poi_receive_cent").isNull()).isTrue();
        assertThat(row.path("logistics_fee_cent").isNull()).isTrue();
        assertThat(row.path("platform_service_fee_cent").isNull()).isTrue();
        assertThat(row.path("source_updated_at").isNull()).isTrue();
        assertThat(row.path("poi_name").isNull()).isTrue();
        // 商品数组缺失时条目数为 0（这是数量，不是金额，0 是真实事实）。
        assertThat(row.path("item_count").asInt()).isZero();
    }

    @Test
    void shouldTreatEmptyCentStringAsNullBecauseOfficialPayloadMayBeBlank() throws Exception {
        String payload = """
                {
                  "notifyType": "441",
                  "order_id": "9000000000000000001",
                  "fields": {
                    "app_id": "10001", "app_poi_code": "2000001",
                    "status": "8", "payType": "2",
                    "total": "11.60", "originalPrice": "12.90", "shippingFee": "0.0",
                    "ctime": "1796537609", "timestamp": "1796539414"
                  },
                  "structured": { "poiReceiveDetail": { "onlinePayment": "" } }
                }
                """;

        JsonNode row = mapper.readTree(execute("application/json", payload).outputContent())
                .path("rows").get(0);
        assertThat(row.path("online_payment_cent").isNull()).isTrue();
    }

    // ---------------------------------------------------------------- 回调类型边界

    @Test
    void shouldRejectDeliveryCallbackBecauseItCarriesNoOrderFacts() {
        // 440 与 441 共用 sourceId，因此必然到达本 Executor；它没有 status/payType/total/ctime。
        String delivery = """
                {
                  "notifyType": "440",
                  "order_id": "9000000000000000006",
                  "fields": { "app_id": "10001", "app_poi_code": "2000005", "logistics_status": "20",
                              "timestamp": "1796539410" },
                  "structured": {}
                }
                """;
        assertFailure(delivery, "MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_440");
    }

    @Test
    void shouldRejectMealAssessmentAndMealDoneCallbacks() {
        assertFailure("""
                {"notifyType":"855","order_id":"9000000000000000007",
                 "fields":{"app_id":"10001","app_poi_code":"2000007","food_done_status":"1",
                           "on_time_status":"2","timestamp":"1796539412"},"structured":{}}
                """, "MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_855");

        assertFailure("""
                {"notifyType":"969","order_id":"9000000000000011",
                 "fields":{"app_id":"10001","app_poi_code":"2000009","timestamp":"1796539408"},
                 "structured":{}}
                """, "MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_969");
    }

    @Test
    void shouldRejectRefundCallbackInsteadOfDisguisingItAsOrder() {
        // 退款族没有 Executor；即便误配路由到订单 taskType，也必须显式拒绝。
        assertFailure("""
                {"notifyType":"205","refund_id":"80000000001",
                 "fields":{"order_id":"9000000000000000012","refund_id":"80000000001",
                           "notify_type":"part","res_type":"2","money":"7.17","ctime":"1796538930",
                           "timestamp":"1796538931"},"structured":{}}
                """, "MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_205");
    }

    @Test
    void shouldRequireNotifyTypeToDecideCallbackFamily() {
        assertFailure("""
                {"order_id":"9000000000000000001","fields":{},"structured":{}}
                """, "MEITUAN_ORDER_NOTIFY_TYPE_MISSING");
    }

    // ---------------------------------------------------------------- 必备字段

    @Test
    void shouldRequireEveryOrderFactThatTheContractDeclaresNotNull() {
        assertFailure(payloadWithFields("""
                {"app_poi_code":"2000001","status":"2","payType":"2","total":"1.00",
                 "originalPrice":"1.00","shippingFee":"0.00","ctime":"1","timestamp":"1"}
                """), "MEITUAN_ORDER_APP_ID_INVALID");

        assertFailure(payloadWithFields("""
                {"app_id":"10001","status":"2","payType":"2","total":"1.00",
                 "originalPrice":"1.00","shippingFee":"0.00","ctime":"1","timestamp":"1"}
                """), "MEITUAN_ORDER_POI_CODE_INVALID");

        assertFailure(payloadWithFields("""
                {"app_id":"10001","app_poi_code":"2000001","payType":"2","total":"1.00",
                 "originalPrice":"1.00","shippingFee":"0.00","ctime":"1","timestamp":"1"}
                """), "MEITUAN_ORDER_STATUS_INVALID");

        assertFailure(payloadWithFields("""
                {"app_id":"10001","app_poi_code":"2000001","status":"2","total":"1.00",
                 "originalPrice":"1.00","shippingFee":"0.00","ctime":"1","timestamp":"1"}
                """), "MEITUAN_ORDER_PAY_TYPE_INVALID");
    }

    @Test
    void shouldSurfaceAmountAndTimestampRulesFromTheContract() {
        assertFailure(payloadWithFields("""
                {"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                 "total":"-1.00","originalPrice":"1.00","shippingFee":"0.00",
                 "ctime":"1","timestamp":"1"}
                """), "ODS_MEITUAN_ORDER_AMOUNT_NEGATIVE_TOTAL_AMOUNT_YUAN");

        assertFailure(payloadWithFields("""
                {"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                 "total":"1.005","originalPrice":"1.00","shippingFee":"0.00",
                 "ctime":"1","timestamp":"1"}
                """), "ODS_MEITUAN_ORDER_AMOUNT_SCALE_EXCEEDED_TOTAL_AMOUNT_YUAN");

        assertFailure(payloadWithFields("""
                {"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                 "total":"1.00","originalPrice":"1.00","shippingFee":"0.00",
                 "ctime":"not-a-time","timestamp":"1"}
                """), "ODS_MEITUAN_ORDER_TIMESTAMP_INVALID_ORDER_CREATED_AT");
    }

    @Test
    void shouldRejectNonIntegerCentAndNonArrayItems() {
        assertFailure("""
                {"notifyType":"441","order_id":"9000000000000000001",
                 "fields":{"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                           "total":"1.00","originalPrice":"1.00","shippingFee":"0.00",
                           "ctime":"1","timestamp":"1"},
                 "structured":{"poiReceiveDetail":{"onlinePayment":"12.5"}}}
                """, "MEITUAN_ORDER_CENT_INVALID_ONLINEPAYMENT");

        assertFailure("""
                {"notifyType":"441","order_id":"9000000000000000001",
                 "fields":{"app_id":"10001","app_poi_code":"2000001","status":"2","payType":"2",
                           "total":"1.00","originalPrice":"1.00","shippingFee":"0.00",
                           "ctime":"1","timestamp":"1"},
                 "structured":{"wmAppOrderFoods":{"not":"an array"}}}
                """, "MEITUAN_ORDER_ORDER_ITEMS_INVALID");
    }

    @Test
    void shouldRejectMissingOrderIdAndMissingFieldsObject() {
        assertFailure("""
                {"notifyType":"441","fields":{"app_id":"10001","app_poi_code":"2000001","status":"2",
                 "payType":"2","total":"1.00","originalPrice":"1.00","shippingFee":"0.00",
                 "ctime":"1","timestamp":"1"},"structured":{}}
                """, "MEITUAN_ORDER_ORDER_ID_INVALID");

        assertFailure("""
                {"notifyType":"441","order_id":"9000000000000000001"}
                """, "MEITUAN_ORDER_FIELDS_REQUIRED");
    }

    // ---------------------------------------------------------------- 通用失败

    @Test
    void shouldRejectMalformedJsonNonObjectAndTrailingTokens() {
        assertFailure("{not-json", "MEITUAN_ORDER_INPUT_INVALID_JSON");
        assertFailure("[]", "MEITUAN_ORDER_INPUT_INVALID");
        assertFailure("""
                {"notifyType":"441","order_id":"O","fields":{},"structured":{}} {}
                """, "MEITUAN_ORDER_INPUT_INVALID_JSON");
    }

    @Test
    void shouldRejectNonJsonContentType() {
        assertThat(execute("text/plain", orderPayload()))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "MEITUAN_ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE"));
    }

    @Test
    void shouldRequireExactlyOneResolvedInput() {
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(), List.of())))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "MEITUAN_ORDER_INPUT_REFERENCE_COUNT_INVALID"));

        ResolvedExecutionInput input = input("application/json", orderPayload());
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(), List.of(input, input))))
                .isEqualTo(WorkerExecutionResult.failed(
                        "INPUT_VALIDATION", "MEITUAN_ORDER_INPUT_REFERENCE_COUNT_INVALID"));
    }

    @Test
    void shouldRejectAnotherTaskTypeAndMissingContextAsProgrammingErrors() {
        ExecutionSnapshot wrongType = new ExecutionSnapshot(1, "event-1",
                Instant.parse("2026-12-22T00:00:00Z"), "task-1", "attempt-1", 1,
                "PIPELINE_EXECUTION", "pipeline-1", "v1", List.of(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MEITUAN_ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        assertThatThrownBy(() -> executor.execute(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("EXECUTION_SNAPSHOT_REQUIRED");
    }

    // ---------------------------------------------------------------- helpers

    /** 构造一个 441 载荷，只替换 {@code fields}。 */
    private static String payloadWithFields(String fieldsJson) {
        return "{\"notifyType\":\"441\",\"order_id\":\"9000000000000000001\","
                + "\"fields\":" + fieldsJson + ",\"structured\":{}}";
    }

    private void assertFailure(String json, String code) {
        assertThat(execute("application/json", json))
                .isEqualTo(WorkerExecutionResult.failed("INPUT_VALIDATION", code));
    }

    private WorkerExecutionResult execute(String contentType, String json) {
        return executor.execute(new WorkerExecutionContext(
                snapshot(), List.of(input(contentType, json))));
    }

    private static ResolvedExecutionInput input(String contentType, String json) {
        return new ResolvedExecutionInput(
                INPUT_REF, INPUT_VERSION, contentType, json.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-22T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanOrderExecutor.TASK_TYPE, "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        INPUT_REF, INPUT_VERSION)), List.of());
    }
}
