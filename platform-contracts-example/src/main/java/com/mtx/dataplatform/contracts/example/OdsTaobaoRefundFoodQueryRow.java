package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 淘宝闪购退款商品累计查询结果的 ODS 物理行契约（{@code ods_taobao_refund_food_query}）。
 *
 * <p><b>业务定位</b>：保存一次 {@code queryRefundFoodInfos(orderId)} 出站查询的累计快照观察，
 * 由退款通知 23/25/33/35/37/39 触发，且必须存在同订单已持久化的 217 记录。
 * 不是逐笔退款事实，不推导退款支付关联。</p>
 */
public record OdsTaobaoRefundFoodQueryRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderId,
        String triggerNotifyType,
        String triggerSourceEventId,
        String orderAnchorSourceEventId,
        String triggerRequestId,
        String sourceAppId,
        String queryAction,
        long queryResultSeq,
        String queriedAt,
        String queryHttpStatus,
        String goodsListJson,
        String queryResponseJson,
        String resultSummary,
        String queryResponseSha256,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-taobao-refund-food-query";
    public static final String STORAGE_PROFILE_ID = "doris-example-taobao-refund-food-query-v1";
    public static final String OUTPUT_TYPE = "ODS_TAOBAO_REFUND_FOOD_QUERY_V1";
    public static final String TABLE_NAME = "ods_taobao_refund_food_query";
    public static final String QUERY_ACTION_REFUND_FOOD = "queryRefundFoodInfos";

    public static final Set<String> NULLABLE_COLUMNS = Set.of();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern SOURCE_EVENT_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern NOTIFY_TYPE = Pattern.compile("23|25|33|35|37|39");
    private static final String ERROR_PREFIX = "ODS_TAOBAO_REFUND_FOOD_QUERY";

    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_taobao_refund_food_query/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "trigger_notify_type|VARCHAR(16)|NOT_NULL|VALUE",
                    "trigger_source_event_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "order_anchor_source_event_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "trigger_request_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_app_id|VARCHAR(64)|NOT_NULL|VALUE",
                    "query_action|VARCHAR(64)|NOT_NULL|VALUE",
                    "query_result_seq|BIGINT|NOT_NULL|VALUE",
                    "queried_at|VARCHAR(32)|NOT_NULL|VALUE",
                    "query_http_status|VARCHAR(16)|NOT_NULL|VALUE",
                    "goods_list_json|VARCHAR(65533)|NOT_NULL|VALUE",
                    "query_response_json|VARCHAR(65533)|NOT_NULL|VALUE",
                    "result_summary|VARCHAR(256)|NOT_NULL|VALUE",
                    "query_response_sha256|CHAR(64)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("trigger_notify_type", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("trigger_source_event_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("order_anchor_source_event_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("trigger_request_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_app_id", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("query_action", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("query_result_seq", "BIGINT", false, false),
                    new ClaimOutputSchema.Column("queried_at", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("query_http_status", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("goods_list_json", "VARCHAR(65533)", false, false),
                    new ClaimOutputSchema.Column("query_response_json", "VARCHAR(65533)", false, false),
                    new ClaimOutputSchema.Column("result_summary", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("query_response_sha256", "CHAR(64)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public OdsTaobaoRefundFoodQueryRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderId, "order_id", SCHEMA.maxCharacterLength("order_id"));
        if (triggerNotifyType == null || !NOTIFY_TYPE.matcher(triggerNotifyType).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TRIGGER_NOTIFY_TYPE_INVALID");
        }
        requirePattern(triggerSourceEventId, "trigger_source_event_id", SOURCE_EVENT_ID);
        requirePattern(orderAnchorSourceEventId, "order_anchor_source_event_id", SOURCE_EVENT_ID);
        requireText(triggerRequestId, "trigger_request_id", SCHEMA.maxCharacterLength("trigger_request_id"));
        requireText(sourceAppId, "source_app_id", SCHEMA.maxCharacterLength("source_app_id"));
        requireText(queryAction, "query_action", SCHEMA.maxCharacterLength("query_action"));
        if (!QUERY_ACTION_REFUND_FOOD.equals(queryAction)) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_QUERY_ACTION_INVALID");
        }
        if (queryResultSeq < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_QUERY_RESULT_SEQ_INVALID");
        }
        queriedAt = normalizeInstant(queriedAt, "queried_at");
        requireText(queryHttpStatus, "query_http_status", SCHEMA.maxCharacterLength("query_http_status"));
        requireText(goodsListJson, "goods_list_json", SCHEMA.maxCharacterLength("goods_list_json"));
        requireText(queryResponseJson, "query_response_json", SCHEMA.maxCharacterLength("query_response_json"));
        requireText(resultSummary, "result_summary", SCHEMA.maxCharacterLength("result_summary"));
        if (queryResponseSha256 == null || !queryResponseSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_QUERY_RESPONSE_DIGEST_INVALID");
        }
        requireText(inputRef, "input_ref", SCHEMA.maxCharacterLength("input_ref"));
        requireText(inputVersion, "input_version", SCHEMA.maxCharacterLength("input_version"));
        requireText(inputContentType, "input_content_type", SCHEMA.maxCharacterLength("input_content_type"));
        if (rawPayloadSha256 == null || !rawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_RAW_PAYLOAD_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    public static String normalizeInstant(String rawValue, String column) {
        if (rawValue == null || rawValue.isBlank()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TIMESTAMP_REQUIRED:" + column);
        }
        String trimmed = rawValue.trim();
        try {
            return Instant.parse(trimmed).toString();
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TIMESTAMP_INVALID:" + column, exception);
        }
    }

    @Override
    public byte[] canonicalBytes() {
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderId, triggerNotifyType, triggerSourceEventId, orderAnchorSourceEventId,
                triggerRequestId, sourceAppId, queryAction, Long.toString(queryResultSeq),
                queriedAt, queryHttpStatus, goodsListJson, queryResponseJson, resultSummary,
                queryResponseSha256, inputRef, inputVersion, inputContentType, rawPayloadSha256));
    }

    @Override
    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    private static void requireIdentity(String value, String field) {
        if (value == null || !SAFE_IDENTITY.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static void requirePattern(String value, String field, Pattern pattern) {
        if (value == null || !pattern.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_" + field.toUpperCase(Locale.ROOT) + "_INVALID");
        }
    }
}
