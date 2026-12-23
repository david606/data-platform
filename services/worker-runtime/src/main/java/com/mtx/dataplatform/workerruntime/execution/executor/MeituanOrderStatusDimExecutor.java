package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.contracts.example.MeituanOrderStatusDimension;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * ODS → DIM 的美团订单状态维度转换 Executor。
 *
 * <p><b>输入</b>：{@code ods-row://ods_meituan_order/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}}
 * 指向的一条 ODS 物理行（由 {@code OdsRowInputResolver} 读取并校验摘要）。</p>
 *
 * <p><b>输出</b>：{@code DIM_MEITUAN_ORDER_STATUS_V1}，恰好一行。</p>
 *
 * <p><b>为什么读整条 ODS 行却只用 {@code raw_status}</b>：复用已经验证的 {@code ods-row://}
 * 读取通道，可以零成本获得<b>固定版本 + 内容摘要校验</b>的来源证据；本 Executor 只从中取
 * {@code raw_status} 与来源追溯字段，不读取、不传播任何订单金额或时间。
 * 这样 DIM 行与 ODS 行有可审计的对应关系，而不是凭空生成。</p>
 *
 * <p><b>维度语义</b>：{@code order_status} / {@code status_mapping_evidence} 一律委托
 * {@link MeituanOrderStatusDimension}，与 DWD 共用同一份映射，避免两层对同一
 * {@code raw_status} 给出不同结论。</p>
 *
 * <p><b>不做的事</b>：不做跨 Claim 聚合、不写订单号、不推断 {@code status=2} 的业务含义、
 * 不引入 ODS 之外的任何字段。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-dim-status",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanOrderStatusDimExecutor implements WorkerExecutor {

    /** 任务类型：与路由配置中的 {@code task-type} 必须逐字相等。 */
    public static final String TASK_TYPE = "MEITUAN_ORDER_STATUS_DIM_TRANSFORM";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;

    public MeituanOrderStatusDimExecutor(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("MEITUAN_DIM_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_DIM_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (input.contentType() == null || !input.contentType().toLowerCase(Locale.ROOT)
                .startsWith("application/json")) {
            return invalid("MEITUAN_DIM_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }

        final JsonNode document;
        try {
            document = mapper.readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_DIM_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_DIM_INPUT_INVALID");
        }

        // 只取维度键与来源追溯字段；订单金额、数量、时间一律不读。
        final String rawStatus;
        final String sourceTaskId;
        final String sourceAttemptId;
        final String sourceRawPayloadSha256;
        try {
            rawStatus = requiredText(document, "raw_status");
            sourceTaskId = requiredText(document, "task_id");
            sourceAttemptId = requiredText(document, "attempt_id");
            sourceRawPayloadSha256 = requiredText(document, "raw_payload_sha256");
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final MeituanOrderStatusDimension.Dimension dimension;
        try {
            dimension = MeituanOrderStatusDimension.describe(rawStatus);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        // 输出行只包含业务列（不含 Claim 四元组）：
        // task_id / attempt_id / fencing_token / claim_generation 由
        // DimMeituanOrderStatusOutputTypeWriter.parse() 从本次 Claim 的 ClaimIdentity 注入，
        // Executor 不参与身份构造，避免写出与 Claim 不一致的物理身份。
        final DimOutputRow row = new DimOutputRow(
                dimension.rawStatus(),
                dimension.orderStatus(),
                dimension.statusMappingEvidence(),
                dimension.statusDescription(),
                // 布尔与数值必须是字符串：解析器只接受 textual 值。
                Boolean.toString(dimension.businessUsable()),
                MeituanOrderStatusDimension.SPEC_REFERENCE,
                MeituanOrderStatusDimension.MAPPING_RULE_VERSION,
                sourceTaskId,
                sourceAttemptId,
                sourceRawPayloadSha256);

        try {
            String output = mapper.writeValueAsString(new DimOutput(
                    DimMeituanOrderStatusRow.OUTPUT_TYPE, List.of(row)));
            return WorkerExecutionResult.succeeded(output);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_DIM_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    /** 必填文本：缺失或空白即拒绝，不做默认值补齐。 */
    private static String requiredText(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull()) {
            throw new IllegalArgumentException("MEITUAN_DIM_FIELD_REQUIRED:" + field);
        }
        String text = node.asText();
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("MEITUAN_DIM_FIELD_REQUIRED:" + field);
        }
        return text.trim();
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "MEITUAN_DIM_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }

    /** 输出正文：{@code {"output_type":"...","rows":[...]}}。 */
    private record DimOutput(String output_type, List<DimOutputRow> rows) {
    }

    /**
     * 输出正文中的业务行（不含 Claim 四元组）。
     *
     * <p>{@code business_usable} 也必须是 JSON 字符串（{@code "true"} / {@code "false"}）：
     * 解析器只接受 textual 值。</p>
     */
    private record DimOutputRow(
            String raw_status,
            String order_status,
            String status_mapping_evidence,
            String status_description,
            String business_usable,
            String spec_reference,
            String mapping_rule_version,
            String source_task_id,
            String source_attempt_id,
            String source_raw_payload_sha256
    ) {
    }
}
