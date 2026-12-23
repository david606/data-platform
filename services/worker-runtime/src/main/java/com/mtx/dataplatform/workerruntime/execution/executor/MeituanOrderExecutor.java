package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 美团外卖订单 ODS 的 Executor：把一条已解析的美团订单报文转成不可变的 ODS 订单行。
 *
 * <p>职责边界（与 {@link OrderWorkerExecutor} / {@link PaymentObservationExecutor} 一致）：
 * 只做「输入校验 + 生成输出正文」，不接触存储、Claim 凭证或任务状态；
 * 持久化与 Manifest 由 Runner 与输出 Writer 负责。</p>
 *
 * <p><b>taskType 使用独立的 {@code MEITUAN_ORDER_OBSERVATION}</b>，而不是内置的
 * {@code PIPELINE_EXECUTION}。原因见 {@link WorkerExecutorRegistry}：内置
 * {@code MockWorkerExecutor} 与 {@link OrderWorkerExecutor} 已共用 {@code PIPELINE_EXECUTION}
 * 并靠布尔开关互斥；独立 taskType 完全避开该开关，也不会把美团订单写进 POC 表。</p>
 *
 * <p><b>只接受 441（非接单订单状态回调），其余回调显式拒绝</b>：美团订单族 441 / 440 / 855 / 969
 * 共用同一个 {@code sourceId}（平台按 {@code sourceId} 精确路由，一个 sourceId 只能对应一个
 * taskType），因此 440（配送）/ 855（出餐考核）/ 969（出餐完成）<b>也会到达本 Executor</b>。
 * 这三类报文实测<b>不含</b> {@code status} / {@code payType} / {@code total} / {@code ctime}，
 * 把它们补成默认值就是伪造业务事实，所以本类返回 {@code MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED}
 * 明确失败，而不是静默成功或写入残缺行。这与 E1 对 172 变体的既有拒绝方式一致。</p>
 *
 * <p><b>输入契约（来源：{@code MeituanEventMapper} 产出的平台 JSON）</b>：</p>
 * <pre>
 * {
 *   "notifyType": "441",                  // 必填，必须等于 441
 *   "order_id": "9000000000000000001",    // 根层业务键，必填
 *   "fields": { "status": "2", "payType": "2", "total": "17.25", ... },
 *   "structured": { "poiReceiveDetail": {...}, "wmAppOrderFoods": [...] }
 * }
 * </pre>
 *
 * <p><b>不做语义推断</b>：{@code status} / {@code payType} 原样落 {@code raw_status} /
 * {@code raw_pay_type}，不映射为 {@code ACCEPTED} 之类的标准状态（映射规则本身仍是
 * {@code UNVERIFIED}，属 DWD 层职责）。</p>
 *
 * <p><b>缺失值不补齐</b>：{@code poiReceiveDetail} 内的金额、{@code utime}、
 * {@code wm_poi_name} 缺失时落 NULL，不填 0、不填空串。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-order",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanOrderExecutor implements WorkerExecutor {

    /** 任务类型：与路由配置中的 {@code task-type} 必须逐字相等。 */
    public static final String TASK_TYPE = "MEITUAN_ORDER_OBSERVATION";

    /**
     * 唯一支持的官方回调编号。
     *
     * <p>只支持 441 是刻意的范围限制，不是遗漏：其余订单族回调不携带订单事实。</p>
     */
    public static final String SUPPORTED_CALLBACK_TYPE = "441";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ORDER_ID_LENGTH = 128;
    private static final int MAX_APP_ID_LENGTH = 64;
    private static final int MAX_POI_CODE_LENGTH = 64;
    private static final int MAX_POI_NAME_LENGTH = 256;
    private static final int MAX_RAW_CODE_LENGTH = 16;

    private final ObjectMapper mapper;

    public MeituanOrderExecutor(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (context == null || context.snapshot() == null) {
            throw new IllegalArgumentException("EXECUTION_SNAPSHOT_REQUIRED");
        }
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("MEITUAN_ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_ORDER_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("MEITUAN_ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("MEITUAN_ORDER_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_ORDER_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_ORDER_INPUT_INVALID");
        }

        // ① 回调类型必须先判定：非 441 的报文连订单事实都没有，后续字段校验没有意义。
        JsonNode notifyTypeNode = document.get("notifyType");
        if (notifyTypeNode == null || !notifyTypeNode.isTextual() || notifyTypeNode.asText().isBlank()) {
            return invalid("MEITUAN_ORDER_NOTIFY_TYPE_MISSING");
        }
        String callbackType = notifyTypeNode.asText().trim();
        if (!SUPPORTED_CALLBACK_TYPE.equals(callbackType)) {
            // 保留回调编号便于定位，同时满足 safeErrorCode 的字符集（不含冒号、全大写）。
            return invalid("MEITUAN_ORDER_CALLBACK_TYPE_UNSUPPORTED_" + callbackType);
        }

        // ② 订单必备事实：缺失即拒绝，不做默认值补齐。
        JsonNode orderIdNode = document.get("order_id");
        if (orderIdNode == null || !orderIdNode.isTextual()
                || orderIdNode.asText().isBlank()
                || orderIdNode.asText().length() > MAX_ORDER_ID_LENGTH) {
            return invalid("MEITUAN_ORDER_ORDER_ID_INVALID");
        }
        JsonNode fields = document.get("fields");
        if (fields == null || !fields.isObject()) {
            return invalid("MEITUAN_ORDER_FIELDS_REQUIRED");
        }

        String sourceAppId = requiredText(fields, "app_id", MAX_APP_ID_LENGTH);
        if (sourceAppId == null) {
            return invalid("MEITUAN_ORDER_APP_ID_INVALID");
        }
        String poiCode = requiredText(fields, "app_poi_code", MAX_POI_CODE_LENGTH);
        if (poiCode == null) {
            return invalid("MEITUAN_ORDER_POI_CODE_INVALID");
        }
        String rawStatus = requiredText(fields, "status", MAX_RAW_CODE_LENGTH);
        if (rawStatus == null) {
            return invalid("MEITUAN_ORDER_STATUS_INVALID");
        }
        String rawPayType = requiredText(fields, "payType", MAX_RAW_CODE_LENGTH);
        if (rawPayType == null) {
            return invalid("MEITUAN_ORDER_PAY_TYPE_INVALID");
        }

        final String totalAmount;
        final String originalAmount;
        final String shippingFee;
        try {
            totalAmount = OdsMeituanOrderRow.normalizeAmount(fields.path("total").asText(null), "total_amount_yuan");
            originalAmount = OdsMeituanOrderRow.normalizeAmount(
                    fields.path("originalPrice").asText(null), "original_amount_yuan");
            shippingFee = OdsMeituanOrderRow.normalizeAmount(
                    fields.path("shippingFee").asText(null), "shipping_fee_yuan");
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final String orderCreatedAt;
        final String sourceEventAt;
        final String sourceUpdatedAt;
        try {
            orderCreatedAt = OdsMeituanOrderRow.normalizeInstant(
                    fields.path("ctime").asText(null), "order_created_at", false);
            sourceEventAt = OdsMeituanOrderRow.normalizeInstant(
                    fields.path("timestamp").asText(null), "source_event_at", false);
            sourceUpdatedAt = OdsMeituanOrderRow.normalizeInstant(
                    fields.path("utime").asText(null), "source_updated_at", true);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        // ③ 可空事实：缺失即 NULL，绝不补 0 / 空串。
        String poiName = optionalText(fields, "wm_poi_name", MAX_POI_NAME_LENGTH);
        JsonNode structured = document.get("structured");
        JsonNode poiReceiveDetail = structured == null ? null : structured.get("poiReceiveDetail");

        final Long onlinePaymentCent;
        final Long poiReceiveCent;
        final Long logisticsFeeCent;
        final Long platformServiceFeeCent;
        try {
            onlinePaymentCent = optionalCent(poiReceiveDetail, "onlinePayment");
            poiReceiveCent = optionalCent(poiReceiveDetail, "wmPoiReceiveCent");
            logisticsFeeCent = optionalCent(poiReceiveDetail, "logisticsFee");
            platformServiceFeeCent = optionalCent(poiReceiveDetail, "foodShareFeeChargeByPoi");
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final int itemCount;
        try {
            itemCount = itemCount(structured == null ? null : structured.get("wmAppOrderFoods"));
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        byte[] rawPayload = input.content();
        try {
            // 摘要基于 Resolver 已校验的原始字节，不对 JSON 重新序列化。
            MeituanOrderRow row = new MeituanOrderRow(
                    callbackType,
                    orderIdNode.asText(),
                    sourceAppId,
                    poiCode,
                    poiName,
                    rawStatus,
                    rawPayType,
                    totalAmount,
                    originalAmount,
                    shippingFee,
                    // 四个分值列：NULL 保持 null，非 NULL 转字符串。见 MeituanOrderRow 的类注释。
                    centOrNull(onlinePaymentCent),
                    centOrNull(poiReceiveCent),
                    centOrNull(logisticsFeeCent),
                    centOrNull(platformServiceFeeCent),
                    // 转成字符串：解析器只接受 textual 值（见 MeituanOrderRow 的类注释）。
                    Integer.toString(itemCount),
                    orderCreatedAt,
                    sourceEventAt,
                    sourceUpdatedAt,
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new MeituanOrderOutput(OdsMeituanOrderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_ORDER_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    /** 必填文本：缺失、空白或超长返回 {@code null}，由调用方决定错误码。 */
    private static String requiredText(JsonNode fields, String name, int maxLength) {
        String value = optionalText(fields, name, maxLength);
        return value == null ? null : value;
    }

    /** 可选文本：缺失返回 {@code null}；存在但空白视为非法（返回 {@code null} 交给调用方判定）。 */
    private static String optionalText(JsonNode fields, String name, int maxLength) {
        JsonNode node = fields.get(name);
        if (node == null || node.isNull() || !node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        if (value.isBlank() || value.length() > maxLength) {
            return null;
        }
        return value;
    }

    /**
     * 可空分值为 {@code null}：字段缺失、为 null 或空串都表示「来源未提供」。
     *
     * <p>注意「空串 → NULL」只适用于这些可空金额字段；官方写明部分字段可能为空串，
     * 空串不代表 0。非空值必须是整数文本，否则拒绝整条输出。</p>
     */
    private static Long optionalCent(JsonNode poiReceiveDetail, String name) {
        if (poiReceiveDetail == null || !poiReceiveDetail.isObject()) {
            return null;
        }
        JsonNode node = poiReceiveDetail.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            String text = node.asText().trim();
            if (text.isEmpty()) {
                return null;
            }
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("MEITUAN_ORDER_CENT_INVALID:" + name, exception);
            }
        }
        throw new IllegalArgumentException("MEITUAN_ORDER_CENT_INVALID:" + name);
    }

    /**
     * 分值转输出字符串。
     *
     * <p>{@code null} 必须保持 {@code null}（序列化为 JSON {@code null}），
     * 不能变成 {@code "0"} 或 {@code 0} —— 那会把「来源未提供」伪装成「来源给了 0」。
     * 非 null 转字符串，满足解析器只接受 textual 值的契约。</p>
     */
    private static String centOrNull(Long value) {
        return value == null ? null : Long.toString(value);
    }

    /** 商品条目数：数组长度；缺失或非数组按 0 处理（不是金额，不做精度判断）。 */
    private static int itemCount(JsonNode wmAppOrderFoods) {
        if (wmAppOrderFoods == null || wmAppOrderFoods.isNull()) {
            return 0;
        }
        if (!wmAppOrderFoods.isArray()) {
            throw new IllegalArgumentException("MEITUAN_ORDER_ORDER_ITEMS_INVALID");
        }
        return wmAppOrderFoods.size();
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        return "application/json".equals(mediaType.toLowerCase(Locale.ROOT));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static WorkerExecutionResult invalid(String safeErrorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, safeErrorCode);
    }

    /**
     * 把契约抛出的错误码收敛成 {@code safeErrorCode} 允许的字符集。
     *
     * <p>契约层的错误码带列名（例如 {@code ODS_MEITUAN_ORDER_AMOUNT_NEGATIVE:total_amount_yuan}），
     * 便于定位是哪一列被拒；但 {@link WorkerExecutionResult} 的 safeErrorCode 只允许
     * {@code [A-Z][A-Z0-9_.-]{0,127}}。这里把冒号替换为下划线并统一大写，
     * 既保留「哪一列」的信息，又不会让失败结果构造本身抛异常。</p>
     */
    static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "MEITUAN_ORDER_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record MeituanOrderOutput(String output_type, List<MeituanOrderRow> rows) {
    }

    /**
     * 输出正文中的业务行。
     *
     * <p>可空字段使用 {@link Long} / {@code null}，序列化后是 JSON {@code null}，
     * 由 {@code ClaimOutputContentParser.parseSingleRowWithNullables} 解析为真正 NULL。</p>
     *
     * <p><b>所有列都必须是 JSON 字符串</b>（包括 {@code item_count}）。原因是
     * {@code ClaimOutputContentParser.parseSingleRowWithNullables} 只接受
     * {@code value.isTextual()} 的值：非文本值（例如 JSON 数字 {@code 4}）会被判为
     * 「字段缺失」并抛出 {@code ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED}。
     * E2-02-02 的真实回调正是因此失败 —— 此前 {@code item_count} 声明为 {@code int}，
     * 序列化后是数字，而单测从未把 Executor 的真实输出交给解析器，所以未暴露。</p>
     */
    private record MeituanOrderRow(
            String callback_type,
            String order_id,
            String source_app_id,
            String poi_code,
            String poi_name,
            String raw_status,
            String raw_pay_type,
            String total_amount_yuan,
            String original_amount_yuan,
            String shipping_fee_yuan,
            // 必须是字符串：解析器只接受 textual 值。NULL 仍序列化为 JSON null。
            String online_payment_cent,
            String poi_receive_cent,
            String logistics_fee_cent,
            String platform_service_fee_cent,
            // 必须是字符串：解析器只接受 textual 值。见类注释。
            String item_count,
            String order_created_at,
            String source_event_at,
            String source_updated_at,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
