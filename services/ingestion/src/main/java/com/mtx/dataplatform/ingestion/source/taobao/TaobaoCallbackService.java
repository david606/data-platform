package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import com.mtx.dataplatform.ingestion.event.IngestionReceipt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 淘宝闪购回调接入编排：原始留存 → 验签 → 二次解析 → 映射 → 现有 Ingestion。
 *
 * <p>第一阶段接受 217 与退款通知 23/25/33/35/37/39。未支持类型返回失败 ACK，不得当作已接入。
 * 只有 {@link IngestionEventService#ingest} 成功提交后（217），或退款通知原文留存完成
 * 后（即使因缺少 217 锚点未创建查询任务），才允许返回 {@code {"message":"ok"}}。
 * 验签失败返回 {@code {"message":"400"}}，其它失败返回 {@code {"message":"fail."}}。</p>
 */
@Service
public class TaobaoCallbackService {
    private static final Logger log = LoggerFactory.getLogger(TaobaoCallbackService.class);

    static final String ACK_OK = "{\"message\":\"ok\"}";
    static final String ACK_BAD_SIGNATURE = "{\"message\":\"400\"}";
    static final String ACK_FAIL = "{\"message\":\"fail.\"}";
    static final String SKIP_NO_ORDER_ANCHOR = "TAOBAO_REFUND_QUERY_SKIPPED_NO_ORDER_ANCHOR";

    private final TaobaoRawCallbackRepository rawCallbacks;
    private final IngestionEventService ingestion;
    private final TaobaoOrderAnchorRepository orderAnchors;
    private final TaobaoCallbackParser parser;
    private final TaobaoEventMapper mapper;
    private final ObjectMapper objectMapper;
    private final TaobaoSignatureVerifier verifier;
    private final String requestUrl;
    private final boolean requireSignature;

    public TaobaoCallbackService(TaobaoRawCallbackRepository rawCallbacks,
            IngestionEventService ingestion,
            TaobaoOrderAnchorRepository orderAnchors,
            TaobaoCallbackParser parser,
            TaobaoEventMapper mapper,
            ObjectMapper objectMapper,
            @Value("${ingestion.taobao.app-secret:}") String appSecret,
            @Value("${ingestion.taobao.request-url:}") String requestUrl,
            @Value("${ingestion.taobao.require-signature:true}") boolean requireSignature) {
        this.rawCallbacks = rawCallbacks;
        this.ingestion = ingestion;
        this.orderAnchors = orderAnchors;
        this.parser = parser;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.verifier = new TaobaoSignatureVerifier(appSecret, objectMapper);
        this.requestUrl = requestUrl == null || requestUrl.isBlank()
                ? TaobaoCallbackParser.CALLBACK_PATH : requestUrl.trim();
        this.requireSignature = requireSignature;
        if (requireSignature && !verifier.configured()) {
            log.warn("ingestion.taobao.app-secret 未配置：所有淘宝闪购回调将被拒绝"
                    + "（TAOBAO_SIGNATURE_NOT_CONFIGURED）。如仅在本地联调且明确接受不验签，"
                    + "可设置 ingestion.taobao.require-signature=false，此时证据等级为 SKIPPED，"
                    + "不得作为真实平台验签证据。");
        }
    }

    public CallbackResult handle(String contentType, byte[] rawBody) {
        Instant receivedAt = Instant.now();
        if (!isJsonContentType(contentType)) {
            return CallbackResult.failed("TAOBAO_CONTENT_TYPE_UNSUPPORTED", null);
        }
        if (rawBody == null || rawBody.length == 0) {
            return CallbackResult.failed("TAOBAO_PAYLOAD_EMPTY", null);
        }

        String notifyTypeHint = parser.bestEffortType(rawBody);
        String rawSourceId = TaobaoCallbackParser.isRefundNotifyType(notifyTypeHint)
                ? TaobaoCallbackParser.REFUND_QUERY_SOURCE_ID : TaobaoCallbackParser.SOURCE_ID;
        String rawNotifyType = notifyTypeHint == null || notifyTypeHint.isBlank() ? "unknown" : notifyTypeHint;
        String rawCallbackId = rawCallbacks.insertReceived(new TaobaoRawCallbackRepository.ReceivedCallback(
                rawSourceId, null, rawNotifyType, null,
                requestUrl, contentType == null ? "" : contentType, rawBody, sha256(rawBody), receivedAt));

        String signature = parser.signatureOf(rawBody);
        TaobaoSignatureVerifier.Outcome signatureOutcome = verifier.verify(rawBody, signature);
        String signatureStatus = switch (signatureOutcome) {
            case VERIFIED -> "VERIFIED";
            case NOT_CONFIGURED -> requireSignature ? "REJECTED" : "SKIPPED";
            default -> "REJECTED";
        };
        String evidenceOrderId = parser.bestEffortOrderId(rawBody);
        String evidenceAppId = parser.bestEffortAppId(rawBody);

        if (signatureOutcome == TaobaoSignatureVerifier.Outcome.NOT_CONFIGURED && requireSignature) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderId, evidenceAppId,
                    "TAOBAO_SIGNATURE_NOT_CONFIGURED");
            return CallbackResult.failed("TAOBAO_SIGNATURE_NOT_CONFIGURED", rawCallbackId);
        }
        if (signatureOutcome == TaobaoSignatureVerifier.Outcome.SIGNATURE_MISSING
                || signatureOutcome == TaobaoSignatureVerifier.Outcome.REJECTED) {
            String code = signatureOutcome == TaobaoSignatureVerifier.Outcome.SIGNATURE_MISSING
                    ? "TAOBAO_SIGNATURE_MISSING" : "TAOBAO_SIGNATURE_INVALID";
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderId, evidenceAppId, code);
            log.warn("淘宝闪购回调验签失败 rawCallbackId={} code={}", rawCallbackId, code);
            return CallbackResult.badSignature(code, rawCallbackId);
        }

        final TaobaoCallbackParser.ParsedCallback parsed;
        try {
            parsed = parser.parse(rawBody);
        } catch (TaobaoProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderId, evidenceAppId, exception.code());
            return CallbackResult.failed(exception.code(), rawCallbackId);
        }

        if (parsed.refundNotify()) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.orderId(), parsed.appId(), null);
            return handleRefundNotify(rawCallbackId, signatureStatus, parsed, rawBody);
        }

        final byte[] payload;
        try {
            ObjectNode mapped = mapper.map(
                    parsed, parsed.sourceEventId(), parsed.occurredAt(),
                    signatureOutcome == TaobaoSignatureVerifier.Outcome.NOT_CONFIGURED
                            ? TaobaoSignatureVerifier.Outcome.NOT_CONFIGURED
                            : TaobaoSignatureVerifier.Outcome.VERIFIED);
            if (signatureOutcome == TaobaoSignatureVerifier.Outcome.NOT_CONFIGURED) {
                mapped.put("signatureStatus", "SKIPPED");
            }
            payload = objectMapper.writeValueAsBytes(mapped);
        } catch (JsonProcessingException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), parsed.orderId(), parsed.appId(), "TAOBAO_MAPPING_FAILED");
            return CallbackResult.failed("TAOBAO_MAPPING_FAILED", rawCallbackId);
        }

        rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                safeParamsJson(rawBody), parsed.orderId(), parsed.appId(), null);

        final IngestionReceipt receipt;
        try {
            receipt = ingestion.ingest(
                    TaobaoCallbackParser.SOURCE_ID, parsed.sourceInstanceId(), parsed.sourceEventId(),
                    BusinessEventType.ORDER, parsed.occurredAt(),
                    "application/json; charset=utf-8", "taobao-" + rawCallbackId, payload);
        } catch (RuntimeException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.orderId(), parsed.appId(), safeCode(exception));
            log.error("淘宝闪购回调进入 Ingestion 失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return CallbackResult.failed(safeCode(exception), rawCallbackId);
        }

        try {
            byte[] queryPayload = objectMapper.writeValueAsBytes(
                    mapper.mapQueryTask(parsed, parsed.sourceEventId()));
            ingestion.ingest(
                    TaobaoCallbackParser.QUERY_SOURCE_ID, parsed.sourceInstanceId(), parsed.sourceEventId(),
                    BusinessEventType.ORDER, parsed.occurredAt(),
                    "application/json; charset=utf-8", "taobao-query-" + rawCallbackId, queryPayload);
        } catch (JsonProcessingException | RuntimeException exception) {
            log.error("淘宝闪购查询任务入站失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return CallbackResult.failed(exception instanceof RuntimeException runtime
                    ? safeCode(runtime) : "TAOBAO_QUERY_TASK_INGESTION_FAILED", rawCallbackId);
        }

        rawCallbacks.markIngested(rawCallbackId, receipt.ingestionId());
        return CallbackResult.accepted(rawCallbackId, receipt);
    }

    /**
     * 退款通知：原文已留存且验签通过。仅当同订单存在已提交的 217 记录时创建独立查询任务。
     *
     * <p>无 217 锚点时正常 ACK，不创建查询任务；第一阶段不做后续补偿。
     * 查询任务入站失败会使本次 ACK 失败，便于来源重投；Worker 查询执行失败发生在 ACK 之后，
     * 不影响已经成功的通知确认。</p>
     */
    private CallbackResult handleRefundNotify(String rawCallbackId, String signatureStatus,
            TaobaoCallbackParser.ParsedCallback parsed, byte[] rawBody) {
        TaobaoOrderAnchorRepository.OrderAnchor anchor = orderAnchors.findAccepted217(parsed.orderId());
        if (anchor == null) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.orderId(), parsed.appId(), SKIP_NO_ORDER_ANCHOR);
            log.warn("淘宝退款通知已留存但未创建查询任务：同订单无已持久化 217 锚点。"
                            + "第一阶段不自动补偿。rawCallbackId={} orderId={} notifyType={} sourceEventId={} reason={}",
                    rawCallbackId, parsed.orderId(), parsed.type(), parsed.sourceEventId(), SKIP_NO_ORDER_ANCHOR);
            return CallbackResult.acknowledgedWithoutQuery(rawCallbackId, SKIP_NO_ORDER_ANCHOR);
        }

        final IngestionReceipt receipt;
        try {
            byte[] queryPayload = objectMapper.writeValueAsBytes(
                    mapper.mapRefundFoodQueryTask(parsed, parsed.sourceEventId(), anchor.sourceEventId()));
            receipt = ingestion.ingest(
                    TaobaoCallbackParser.REFUND_QUERY_SOURCE_ID, parsed.sourceInstanceId(),
                    parsed.sourceEventId(), BusinessEventType.REFUND, parsed.occurredAt(),
                    "application/json; charset=utf-8", "taobao-refund-query-" + rawCallbackId, queryPayload);
        } catch (JsonProcessingException | RuntimeException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.orderId(), parsed.appId(),
                    exception instanceof RuntimeException runtime
                            ? safeCode(runtime) : "TAOBAO_REFUND_QUERY_TASK_INGESTION_FAILED");
            log.error("淘宝退款查询任务入站失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return CallbackResult.failed(exception instanceof RuntimeException runtime
                    ? safeCode(runtime) : "TAOBAO_REFUND_QUERY_TASK_INGESTION_FAILED", rawCallbackId);
        }

        rawCallbacks.markIngested(rawCallbackId, receipt.ingestionId());
        return CallbackResult.accepted(rawCallbackId, receipt);
    }

    private String safeParamsJson(byte[] rawBody) {
        try {
            var root = objectMapper.readTree(rawBody);
            if (root == null || !root.isObject()) {
                return null;
            }
            Map<String, String> safe = new LinkedHashMap<>();
            root.fields().forEachRemaining(entry -> {
                if ("signature".equals(entry.getKey())) {
                    safe.put("signature", "");
                    return;
                }
                var value = entry.getValue();
                if (value == null || value.isNull()) {
                    return;
                }
                safe.put(entry.getKey(), value.isValueNode() ? value.asText() : value.toString());
            });
            return objectMapper.writeValueAsString(safe);
        } catch (Exception exception) {
            return null;
        }
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
        return "application/json".equals(mediaType);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String safeCode(RuntimeException exception) {
        String message = exception.getMessage();
        if (message != null && message.matches("[A-Z][A-Z0-9_:.]{0,127}")) {
            return message;
        }
        return "TAOBAO_INGESTION_FAILED";
    }

    public record CallbackResult(String ackBody, String code, String rawCallbackId,
            String ingestionId, boolean duplicate) {

        static CallbackResult accepted(String rawCallbackId, IngestionReceipt receipt) {
            return new CallbackResult(ACK_OK, null, rawCallbackId, receipt.ingestionId(), receipt.duplicate());
        }

        static CallbackResult acknowledgedWithoutQuery(String rawCallbackId, String skipReason) {
            return new CallbackResult(ACK_OK, skipReason, rawCallbackId, null, false);
        }

        static CallbackResult badSignature(String code, String rawCallbackId) {
            return new CallbackResult(ACK_BAD_SIGNATURE, code, rawCallbackId, null, false);
        }

        static CallbackResult failed(String code, String rawCallbackId) {
            return new CallbackResult(ACK_FAIL, code, rawCallbackId, null, false);
        }

        public boolean acknowledged() {
            return ACK_OK.equals(ackBody);
        }
    }
}
