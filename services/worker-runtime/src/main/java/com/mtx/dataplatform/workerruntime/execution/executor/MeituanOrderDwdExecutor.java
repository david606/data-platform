package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.MeituanOrderStatusMapping;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * ODS → DWD 的美团订单转换 Executor。
 *
 * <p><b>输入</b>：{@code ods-row://ods_meituan_order/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}}
 * 指向的一条 ODS 物理行（由 {@code OdsRowInputResolver} 读取并校验摘要）。</p>
 *
 * <p><b>输出</b>：{@code DWD_MEITUAN_ORDER_V1}，恰好一行。</p>
 *
 * <p><b>一条 DWD 记录的业务含义</b>：一个美团订单在当前观测点的最新已知状态。
 * 本 Executor 不做「同一订单多次回调收敛」——那是需要跨 Claim 聚合的能力，
 * 现有「一次 Claim = 一行」约束不支持。当前实现是<b>逐 ODS 行一对一转换</b>：
 * 一条 ODS 记录产生一条 DWD 记录，通过 {@code source_task_id} / {@code source_attempt_id}
 * 指回来源。多回调收敛留待后续任务（见交付报告「尚未完成事项」）。</p>
 *
 * <p><b>转换纪律</b>：</p>
 * <ul>
 *   <li>金额、数量、时间逐字段透传，不重算、不四舍五入；</li>
 *   <li>可空字段保持 NULL，不填 0；</li>
 *   <li>{@code raw_status} 原文保留，{@code order_status} 由
 *       {@link MeituanOrderStatusMapping} 映射并同时输出证据等级；</li>
 *   <li>不引入 ODS 之外的任何字段，不伪造支付交易号或退款关联。</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-dwd",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanOrderDwdExecutor implements WorkerExecutor {

    /** 任务类型：与路由配置中的 {@code task-type} 必须逐字相等。 */
    public static final String TASK_TYPE = "MEITUAN_ORDER_DWD_TRANSFORM";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;

    public MeituanOrderDwdExecutor(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("MEITUAN_DWD_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_DWD_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (input.contentType() == null || !input.contentType().toLowerCase(Locale.ROOT)
                .startsWith("application/json")) {
            return invalid("MEITUAN_DWD_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }

        final JsonNode document;
        try {
            document = mapper.readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_DWD_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_DWD_INPUT_INVALID");
        }

        // 来源身份：从 ODS 行本身读取，不从 Claim 推断。
        final String sourceTaskId;
        final String sourceAttemptId;
        final String orderId;
        final String sourceAppId;
        final String poiCode;
        final String rawStatus;
        final String rawPayType;
        final String totalAmountYuan;
        final String originalAmountYuan;
        final String shippingFeeYuan;
        final String orderCreatedAt;
        final String sourceEventAt;
        final String sourceRawPayloadSha256;
        try {
            sourceTaskId = requiredText(document, "task_id");
            sourceAttemptId = requiredText(document, "attempt_id");
            orderId = requiredText(document, "order_id");
            sourceAppId = requiredText(document, "source_app_id");
            poiCode = requiredText(document, "poi_code");
            rawStatus = requiredText(document, "raw_status");
            rawPayType = requiredText(document, "raw_pay_type");
            totalAmountYuan = requiredText(document, "total_amount_yuan");
            originalAmountYuan = requiredText(document, "original_amount_yuan");
            shippingFeeYuan = requiredText(document, "shipping_fee_yuan");
            orderCreatedAt = requiredText(document, "order_created_at");
            sourceEventAt = requiredText(document, "source_event_at");
            sourceRawPayloadSha256 = requiredText(document, "raw_payload_sha256");
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final String poiName = optionalText(document, "poi_name");
        final Long onlinePaymentCent = optionalCent(document, "online_payment_cent");
        final Long poiReceiveCent = optionalCent(document, "poi_receive_cent");
        final Long logisticsFeeCent = optionalCent(document, "logistics_fee_cent");
        final Long platformServiceFeeCent = optionalCent(document, "platform_service_fee_cent");
        final String sourceUpdatedAt = optionalText(document, "source_updated_at");
        final Integer itemCount = optionalInt(document, "item_count");
        if (itemCount == null) {
            return invalid("MEITUAN_DWD_ITEM_COUNT_MISSING");
        }

        // 状态映射：原文保留 + 标准化值 + 证据等级，三者同时输出。
        final MeituanOrderStatusMapping.Mapped mapped;
        try {
            mapped = MeituanOrderStatusMapping.map(rawStatus);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        // 输出行只包含业务列（不含 Claim 四元组）：
        // task_id / attempt_id / fencing_token / claim_generation 由
        // DwdMeituanOrderOutputTypeWriter.parse() 从本次 Claim 的 ClaimIdentity 注入，
        // Executor 不参与身份构造，避免写出与 Claim 不一致的物理身份。
        //
        // 校验在此处完成：金额规范化、时间规范化、必填/可空规则复用契约的静态方法，
        // 保证 Executor 的输出与 DwdMeituanOrderRow 的构造约束一致。
        final DwdOutputRow row;
        try {
            row = new DwdOutputRow(
                    orderId,
                    sourceAppId,
                    poiCode,
                    poiName,
                    rawStatus,
                    mapped.orderStatus(),
                    mapped.evidence(),
                    rawPayType,
                    DwdMeituanOrderRow.normalizeAmount(totalAmountYuan, "total_amount_yuan"),
                    DwdMeituanOrderRow.normalizeAmount(originalAmountYuan, "original_amount_yuan"),
                    DwdMeituanOrderRow.normalizeAmount(shippingFeeYuan, "shipping_fee_yuan"),
                    onlinePaymentCent == null ? null : onlinePaymentCent.toString(),
                    poiReceiveCent == null ? null : poiReceiveCent.toString(),
                    logisticsFeeCent == null ? null : logisticsFeeCent.toString(),
                    platformServiceFeeCent == null ? null : platformServiceFeeCent.toString(),
                    // 必须是字符串：解析器只接受 textual 值。
                    Integer.toString(itemCount),
                    DwdMeituanOrderRow.normalizeInstant(orderCreatedAt, "order_created_at", false),
                    DwdMeituanOrderRow.normalizeInstant(sourceEventAt, "source_event_at", false),
                    DwdMeituanOrderRow.normalizeInstant(sourceUpdatedAt, "source_updated_at", true),
                    sourceTaskId,
                    sourceAttemptId,
                    sourceRawPayloadSha256);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        try {
            String output = mapper.writeValueAsString(new DwdOutput(
                    DwdMeituanOrderRow.OUTPUT_TYPE, List.of(row)));
            return WorkerExecutionResult.succeeded(output);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_DWD_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    /** 必填文本：缺失或空白即拒绝，不做默认值补齐。 */
    private static String requiredText(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull()) {
            throw new IllegalArgumentException("MEITUAN_DWD_FIELD_REQUIRED:" + field);
        }
        String text = node.isTextual() ? node.asText() : node.asText();
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("MEITUAN_DWD_FIELD_REQUIRED:" + field);
        }
        return text.trim();
    }

    /** 可空文本：缺失或显式 null 返回 null；空串视为非法。 */
    private static String optionalText(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText();
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("MEITUAN_DWD_FIELD_BLANK:" + field);
        }
        return text.trim();
    }

    /** 可空分值：缺失或 null 返回 null，绝不返回 0。 */
    private static Long optionalCent(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        String text = node.asText();
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("MEITUAN_DWD_CENT_INVALID:" + field);
        }
    }

    private static Integer optionalInt(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.asInt();
        }
        try {
            return Integer.parseInt(node.asText().trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("MEITUAN_DWD_INT_INVALID:" + field);
        }
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "MEITUAN_DWD_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }

    /** 输出正文：{@code {"output_type":"...","rows":[...]}}。 */
    private record DwdOutput(String output_type, List<DwdOutputRow> rows) {
    }

    /**
     * 输出正文中的业务行（不含 Claim 四元组）。
     *
     * <p>所有列都必须是 JSON 字符串（含 {@code item_count} 与 4 个可空分值列）：
     * 解析器只接受 textual 值。可空列在来源未提供时为 JSON {@code null}。</p>
     */
    private record DwdOutputRow(
            String order_id,
            String source_app_id,
            String poi_code,
            String poi_name,
            String raw_status,
            String order_status,
            String status_mapping_evidence,
            String raw_pay_type,
            String total_amount_yuan,
            String original_amount_yuan,
            String shipping_fee_yuan,
            String online_payment_cent,
            String poi_receive_cent,
            String logistics_fee_cent,
            String platform_service_fee_cent,
            String item_count,
            String order_created_at,
            String source_event_at,
            String source_updated_at,
            String source_task_id,
            String source_attempt_id,
            String source_raw_payload_sha256
    ) {
    }
}
