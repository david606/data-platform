package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import com.mtx.dataplatform.workerruntime.execution.executor.OrderWorkerExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 适配器映射结果与既有下游 Executor 的契约测试。
 *
 * <p><b>为什么需要本类（P2-BUGFIX-01）</b>：P2 审核发现，适配器测试只断言到
 * Ingestion / Outbox，<b>从未把映射结果交给任何 Executor</b>，因此 79 项测试全绿仍掩盖了
 * 「{@code order_id} 只在 {@code fields} 内、下游读根层读不到」的阻断缺陷。本类用<b>真实</b>
 * {@link MeituanEventMapper} 与<b>真实</b> {@link OrderWorkerExecutor} 串起
 * 「form → 映射 → 执行」，专门锁住这条契约。</p>
 *
 * <p><b>证据等级</b>：报文来自 {@code VERIFIED_SAMPLE}（仓库内 12 份脱敏真实样本）。
 * 验签结论仅作为映射入参，<b>本类不参与验签、也不证明任何真实美团验签能力</b>。</p>
 *
 * <p><b>实际测试边界（如实记录，不得当成完整链路已验证）</b>：本类直接构造
 * {@link WorkerExecutionContext}，<b>不经过</b> Kafka 投递、Task Control 建任务、
 * Worker Claim / Lease / Fencing、{@code IngestionRawPayloadResolver} 的 HTTP 取回、
 * 以及 Writer 落 Doris。本类证明的是「Executor 的输入契约被满足」，不是「调度链路已跑通」。
 * 上述环节由既有集成测试与后续 E2 阶段承担。</p>
 *
 * <p><b>跨模块依赖说明</b>：本类引用 {@code worker-runtime} 的 Executor 实现，通过
 * {@code worker-runtime-service} 的 {@code classes} classifier（普通 jar，已排除对方的
 * Flyway 迁移与配置）引入，仅 test scope，不影响任何运行时依赖图。</p>
 */
class MeituanOrderExecutorContractTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MeituanEventMapper MAPPER = new MeituanEventMapper(JSON);

    /** 真实下游 Executor，不是替身。 */
    private static final OrderWorkerExecutor EXECUTOR = new OrderWorkerExecutor(JSON);

    private static final String INPUT_REF =
            "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload";
    /** 与 Ingestion 记录的 payload_sha256 同形态：64 位小写十六进制。 */
    private static final String INPUT_VERSION = "a".repeat(64);

    // ---------------------------------------------------------------- helpers

    private static byte[] sample(String relative) throws IOException {
        return Files.readAllBytes(SAMPLES.resolve(relative));
    }

    /** 走真实解码器 + 真实映射器，返回平台 JSON 字节。 */
    private static byte[] mappedPayload(String relative, MeituanNotifyType type) throws IOException {
        var form = MeituanFormDecoder.decode(sample(relative));
        return JSON.writeValueAsBytes(MAPPER.map(type, form,
                MeituanEventMapper.sourceEventId(type, form),
                MeituanEventMapper.occurredAt(type, form),
                MeituanSignatureVerifier.Outcome.VERIFIED));
    }

    /**
     * 构造真实的 Executor 上下文。
     *
     * <p>{@link ExecutionSnapshot} 是普通 record，不需要数据库或 Claim 即可构造，
     * 因此可以直接驱动 Executor 的公开契约，而不必伪造 Runner。</p>
     */
    private static WorkerExecutionContext context(String taskType, byte[] payload) {
        ExecutionSnapshot snapshot = new ExecutionSnapshot(
                1L,
                "event-1",
                Instant.parse("2026-12-22T00:00:00Z"),
                "task-1",
                "attempt-1",
                1L,
                taskType,
                "00000000-0000-0000-0000-0000000000aa",
                "v1",
                List.of(new ImmutableReference(INPUT_REF, INPUT_VERSION)),
                List.of());
        return new WorkerExecutionContext(snapshot, List.of(
                new ResolvedExecutionInput(INPUT_REF, INPUT_VERSION, "application/json", payload)));
    }

    /** 以 {@code PIPELINE_EXECUTION}（订单投影的既有 taskType）驱动真实 Executor。 */
    private static WorkerExecutionResult executeAsOrderTask(byte[] payload) {
        return EXECUTOR.execute(context("PIPELINE_EXECUTION", payload));
    }

    // ---------------------------------------------------------------- 根层业务键

    @Test
    @DisplayName("VERIFIED_SAMPLE: 订单族映射结果在根层携带 order_id")
    void orderFamilyExposesBusinessKeyAtRoot() throws IOException {
        byte[] payload = mappedPayload("order/non-accepting-order-status-2.form", MeituanNotifyType.ORDER_STATUS);
        JsonNode root = JSON.readTree(payload);

        // 下游读的就是这个位置。
        assertThat(root.has("order_id")).isTrue();
        assertThat(root.get("order_id").isTextual()).isTrue();
        assertThat(root.get("order_id").asText()).isEqualTo("9000000000000000001");

        // 与 fields 中的同名值一致（两者都是 form 解码一次的结果）。
        assertThat(root.path("fields").path("order_id").asText()).isEqualTo("9000000000000000001");
        // 原有结构未被破坏。
        assertThat(root.has("fields")).isTrue();
        assertThat(root.has("structured")).isTrue();
        assertThat(root.path("notifyType").asText()).isEqualTo("441");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 退款族映射结果在根层携带 refund_id，且不伪造 order_id")
    void refundFamilyExposesRefundIdAtRoot() throws IOException {
        byte[] payload = mappedPayload("refund/partial-refund-notify-part.form", MeituanNotifyType.REFUND);
        JsonNode root = JSON.readTree(payload);

        assertThat(root.path("refund_id").asText()).isEqualTo("80000000001");
        // 退款族不得凭空多出 order_id 业务键（order_id 只作为原始字段存在于 fields 中）。
        assertThat(root.has("order_id")).isFalse();
        assertThat(root.path("fields").path("order_id").asText()).isEqualTo("9000000000000000012");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 订单族各回调类型的根层业务键都取自各自报文的 order_id")
    void allOrderFamilyCallbacksExposeTheirOwnOrderId() throws IOException {
        String[][] cases = {
                {"order/non-accepting-order-status-2.form", "order-status", "9000000000000000001"},
                {"order/non-accepting-order-status-4.form", "order-status", "9000000000000000002"},
                {"order/non-accepting-order-status-8.form", "order-status", "9000000000000000003"},
                {"order/non-accepting-order-status-9.form", "order-status", "900000000000000004"},
                {"order/non-accepting-delivery-status.form", "delivery-status", "9000000000000000006"},
                {"order/meal-assessment-food-done-1-on-time-2.form", "meal-assessment", "9000000000000000007"},
                {"order/meal-done.form", "meal-done", "9000000000000011"}
        };
        for (String[] c : cases) {
            var type = MeituanNotifyType.fromPathSegment(c[1]);
            JsonNode root = JSON.readTree(mappedPayload(c[0], type));
            assertThat(root.path("order_id").asText()).as(c[0]).isEqualTo(c[2]);
        }
    }

    // ---------------------------------------------------------------- 真实 Executor 消费

    @Test
    @DisplayName("真实 OrderWorkerExecutor 能读取 order_id 并成功产出输出正文")
    void realOrderExecutorAcceptsMappedOrderPayload() throws IOException {
        byte[] payload = mappedPayload("order/non-accepting-order-status-2.form", MeituanNotifyType.ORDER_STATUS);

        WorkerExecutionResult result = executeAsOrderTask(payload);

        // 修复前这里是 FAILED / ORDER_ID_INVALID。
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        assertThat(result.failureCategory()).isNull();
        assertThat(result.safeErrorCode()).isNull();
        assertThat(result.outputContent()).isNotBlank();

        // 输出正文遵循既有 ODS Order POC 契约，order_id 取自根层业务键。
        JsonNode output = JSON.readTree(result.outputContent());
        assertThat(output.path("output_type").asText()).isEqualTo("ODS_ORDER_POC_V1");
        assertThat(output.path("rows")).hasSize(1);
        assertThat(output.path("rows").get(0).path("order_id").asText()).isEqualTo("9000000000000000001");
        // 输入证据链字段仍由 Executor 生成，未被适配器篡改。
        assertThat(output.path("rows").get(0).path("input_ref").asText()).isEqualTo(INPUT_REF);
        assertThat(output.path("rows").get(0).path("raw_payload_sha256").asText())
                .hasSize(64).matches("[0-9a-f]{64}");
    }

    @Test
    @DisplayName("真实 OrderWorkerExecutor 对所有订单族样本都能成功执行")
    void realOrderExecutorAcceptsEveryOrderFamilySample() throws IOException {
        String[][] cases = {
                {"order/non-accepting-order-status-2.form", "order-status"},
                {"order/non-accepting-order-status-4.form", "order-status"},
                {"order/non-accepting-order-status-8.form", "order-status"},
                {"order/non-accepting-order-status-9.form", "order-status"},
                {"order/non-accepting-delivery-status.form", "delivery-status"},
                {"order/meal-assessment-food-done-1-on-time-2.form", "meal-assessment"},
                {"order/meal-assessment-food-done-2-on-time-0.form", "meal-assessment"},
                {"order/meal-assessment-food-done-2-on-time-1.form", "meal-assessment"},
                {"order/meal-assessment-food-done-3-on-time-2.form", "meal-assessment"},
                {"order/meal-done.form", "meal-done"}
        };
        for (String[] c : cases) {
            byte[] payload = mappedPayload(c[0], MeituanNotifyType.fromPathSegment(c[1]));
            WorkerExecutionResult result = executeAsOrderTask(payload);
            assertThat(result.outcome()).as(c[0]).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        }
    }

    // ---------------------------------------------------------------- 非法输入仍被拒绝

    @Test
    @DisplayName("映射层拒绝缺失业务键，不生成无业务键事件")
    void mapperRejectsMissingBusinessKey() {
        // 订单族缺 order_id。
        var noOrderId = MeituanFormDecoder.decode(
                "app_id=10001&app_poi_code=2&status=2&timestamp=1".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MAPPER.map(MeituanNotifyType.ORDER_STATUS, noOrderId, "e",
                Instant.EPOCH, MeituanSignatureVerifier.Outcome.VERIFIED))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_BUSINESS_KEY_MISSING");

        // 退款族缺 refund_id（即使有 order_id 也不能拿它顶替）。
        var noRefundId = MeituanFormDecoder.decode(
                "order_id=1&app_id=10001&app_poi_code=2&notify_type=part&timestamp=1"
                        .getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MAPPER.map(MeituanNotifyType.REFUND, noRefundId, "e",
                Instant.EPOCH, MeituanSignatureVerifier.Outcome.VERIFIED))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_BUSINESS_KEY_MISSING");
    }

    @Test
    @DisplayName("业务键为空白时同样被拒绝，不当作有效键")
    void mapperRejectsBlankBusinessKey() {
        var blankOrderId = MeituanFormDecoder.decode(
                "order_id=&app_id=10001&app_poi_code=2&timestamp=1".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MAPPER.map(MeituanNotifyType.ORDER_STATUS, blankOrderId, "e",
                Instant.EPOCH, MeituanSignatureVerifier.Outcome.VERIFIED))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_BUSINESS_KEY_MISSING");
    }

    @Test
    @DisplayName("真实 Executor 对缺失根层 order_id 的载荷仍然拒绝（未放宽既有约束）")
    void realOrderExecutorStillRejectsPayloadWithoutRootOrderId() throws IOException {
        // 复现修复前的形态：order_id 只在 fields 内，根层没有。
        var form = MeituanFormDecoder.decode(sample("order/non-accepting-order-status-2.form"));
        ObjectNode mapped = (ObjectNode) JSON.readTree(JSON.writeValueAsBytes(MAPPER.map(
                MeituanNotifyType.ORDER_STATUS, form, "e", Instant.EPOCH,
                MeituanSignatureVerifier.Outcome.VERIFIED)));
        mapped.remove("order_id");

        WorkerExecutionResult result = executeAsOrderTask(JSON.writeValueAsBytes(mapped));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("ORDER_ID_INVALID");
        // 失败结果不得携带输出正文。
        assertThat(result.outputContent()).isNull();
    }

    @Test
    @DisplayName("真实 Executor 对非 JSON 与非对象载荷的既有拒绝行为未变")
    void realOrderExecutorKeepsItsOwnInputValidation() {
        WorkerExecutionResult notJson = executeAsOrderTask("not-json".getBytes(StandardCharsets.UTF_8));
        assertThat(notJson.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(notJson.safeErrorCode()).isEqualTo("ORDER_INPUT_INVALID_JSON");

        WorkerExecutionResult notObject = executeAsOrderTask("[1,2]".getBytes(StandardCharsets.UTF_8));
        assertThat(notObject.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(notObject.safeErrorCode()).isEqualTo("ORDER_INPUT_INVALID");
    }

    @Test
    @DisplayName("taskType 不匹配时 Executor 抛编程错误，不静默成功")
    void executorRejectsMismatchedTaskType() throws IOException {
        byte[] payload = mappedPayload("order/non-accepting-order-status-2.form", MeituanNotifyType.ORDER_STATUS);
        // OrderWorkerExecutor 只接受 PIPELINE_EXECUTION。
        assertThatThrownBy(() -> EXECUTOR.execute(context("PAYMENT_OBSERVATION", payload)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    // ---------------------------------------------------------------- 边界声明

    @Test
    @DisplayName("退款族当前没有可执行 Executor：不得据此声称退款可路由")
    void refundFamilyHasNoExecutableTaskType() {
        // 退款族根层业务键是 refund_id，而既有两个 Executor 都按 order_id 校验，
        // 因此退款事件在 P2 阶段没有可用 taskType。该事实必须显式记录，
        // 不得在路由配置中把退款配成可执行链路（本轮不配置路由）。
        assertThat(MeituanEventMapper.businessKeyField(MeituanNotifyType.REFUND)).isEqualTo("refund_id");
        assertThat(MeituanEventMapper.businessKeyField(MeituanNotifyType.ORDER_STATUS)).isEqualTo("order_id");
    }
}
