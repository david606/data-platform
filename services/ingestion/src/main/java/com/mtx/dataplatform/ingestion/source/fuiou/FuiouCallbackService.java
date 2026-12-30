package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import com.mtx.dataplatform.ingestion.event.IngestionReceipt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 富友订单推送接入编排：原始证据 → 验签 → 解析 → 映射 → 现有 Ingestion。
 *
 * <p>成功 ACK {@code resultCode=000000} 只在 {@link IngestionEventService#ingest} 提交之后返回。
 * 验签失败 {@code resultCode=999999}，且不写入 {@code ingestion_record}。</p>
 */
@Service
public class FuiouCallbackService {

    private static final Logger log = LoggerFactory.getLogger(FuiouCallbackService.class);

    static final String RESULT_OK = "000000";
    static final String RESULT_FAIL = "999999";
    static final String MSG_OK = "成功";
    static final String MSG_SIGN_FAILED = "verify sign failed.";

    private final FuiouRawCallbackRepository rawCallbacks;
    private final IngestionEventService ingestion;
    private final FuiouOrderPushParser parser;
    private final FuiouEventMapper mapper;
    private final ObjectMapper objectMapper;
    private final FuiouSignatureVerifier verifier;
    private final String requestUrl;
    private final boolean requireSignature;

    public FuiouCallbackService(FuiouRawCallbackRepository rawCallbacks,
            IngestionEventService ingestion,
            FuiouOrderPushParser parser,
            FuiouEventMapper mapper,
            ObjectMapper objectMapper,
            @Value("${ingestion.fuiou.callback-secret:}") String callbackSecret,
            @Value("${ingestion.fuiou.request-url:}") String requestUrl,
            @Value("${ingestion.fuiou.require-signature:true}") boolean requireSignature) {
        this.rawCallbacks = rawCallbacks;
        this.ingestion = ingestion;
        this.parser = parser;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.verifier = new FuiouSignatureVerifier(callbackSecret, objectMapper);
        this.requestUrl = requestUrl == null || requestUrl.isBlank()
                ? FuiouOrderPushParser.CALLBACK_PATH : requestUrl.trim();
        this.requireSignature = requireSignature;
        if (requireSignature && !verifier.configured()) {
            log.warn("ingestion.fuiou.callback-secret 未配置：所有富友订单推送将被拒绝"
                    + "（FUIOU_SIGNATURE_NOT_CONFIGURED）。证据等级不得写成真实富友平台验签。");
        }
    }

    public CallbackResult handle(String contentType, byte[] rawBody) {
        Instant receivedAt = Instant.now();
        if (rawBody == null || rawBody.length == 0) {
            return CallbackResult.failed("FUIOU_PAYLOAD_EMPTY", null);
        }
        String bodyText = new String(rawBody, StandardCharsets.UTF_8);

        String rawCallbackId = rawCallbacks.insertReceived(new FuiouRawCallbackRepository.ReceivedCallback(
                FuiouOrderPushParser.SOURCE_ID, null, "order-store-push", null,
                requestUrl, contentType == null ? "" : contentType, rawBody, sha256(rawBody), receivedAt));

        FuiouSignatureVerifier.Outcome signatureOutcome = verifier.verify(bodyText);
        String signatureStatus = switch (signatureOutcome) {
            case VERIFIED -> "VERIFIED";
            case NOT_CONFIGURED -> requireSignature ? "REJECTED" : "SKIPPED";
            default -> "REJECTED";
        };
        String evidenceOrderNo = parser.bestEffortOrderNo(rawBody);
        String evidenceMchntCd = parser.bestEffortMchntCd(rawBody);

        if (signatureOutcome == FuiouSignatureVerifier.Outcome.NOT_CONFIGURED && requireSignature) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderNo, evidenceMchntCd,
                    "FUIOU_SIGNATURE_NOT_CONFIGURED");
            return CallbackResult.failed("FUIOU_SIGNATURE_NOT_CONFIGURED", rawCallbackId);
        }
        if (signatureOutcome == FuiouSignatureVerifier.Outcome.SIGNATURE_MISSING
                || signatureOutcome == FuiouSignatureVerifier.Outcome.REJECTED) {
            String code = signatureOutcome == FuiouSignatureVerifier.Outcome.SIGNATURE_MISSING
                    ? "FUIOU_SIGNATURE_MISSING" : "FUIOU_SIGNATURE_INVALID";
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderNo, evidenceMchntCd, code);
            log.warn("富友订单推送验签失败 rawCallbackId={} code={}", rawCallbackId, code);
            return CallbackResult.badSignature(code, rawCallbackId);
        }

        final FuiouOrderPushParser.ParsedCallback parsed;
        try {
            parsed = parser.parse(rawBody);
        } catch (FuiouProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderNo, evidenceMchntCd, exception.code());
            return CallbackResult.failed(exception.code(), rawCallbackId);
        } catch (Exception exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidenceOrderNo, evidenceMchntCd, "FUIOU_PAYLOAD_INVALID_JSON");
            return CallbackResult.failed("FUIOU_PAYLOAD_INVALID_JSON", rawCallbackId);
        }

        final byte[] payload;
        try {
            ObjectNode mapped = mapper.map(
                    parsed, parsed.occurredAt(),
                    signatureOutcome == FuiouSignatureVerifier.Outcome.NOT_CONFIGURED
                            ? FuiouSignatureVerifier.Outcome.NOT_CONFIGURED
                            : FuiouSignatureVerifier.Outcome.VERIFIED);
            if (signatureOutcome == FuiouSignatureVerifier.Outcome.NOT_CONFIGURED) {
                mapped.put("signatureStatus", "SKIPPED");
            }
            payload = objectMapper.writeValueAsBytes(mapped);
        } catch (JsonProcessingException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), parsed.orderNo(), parsed.mchntCd(), "FUIOU_MAPPING_FAILED");
            return CallbackResult.failed("FUIOU_MAPPING_FAILED", rawCallbackId);
        }

        rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                safeParamsJson(rawBody), parsed.orderNo(), parsed.mchntCd(), null);

        final IngestionReceipt receipt;
        try {
            receipt = ingestion.ingest(
                    FuiouOrderPushParser.SOURCE_ID, parsed.sourceInstanceId(), parsed.sourceEventId(),
                    BusinessEventType.ORDER, parsed.occurredAt(),
                    "application/json; charset=utf-8", "fuiou-" + rawCallbackId, payload);
        } catch (RuntimeException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.orderNo(), parsed.mchntCd(), safeCode(exception));
            log.error("富友订单推送进入 Ingestion 失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return CallbackResult.failed(safeCode(exception), rawCallbackId);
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
            for (String field : new String[] {
                    "orderNo", "orderType", "pushType", "recUpdTm", "mchntCd",
                    "shopId", "orderState", "orderAmt", "payAmt", "crtTm", "channelType", "paySsn"}) {
                JsonNode value = root.get(field);
                if (value != null && value.isValueNode() && !value.isNull()) {
                    safe.put(field, value.asText());
                }
            }
            safe.put("keySign", "");
            return objectMapper.writeValueAsString(safe);
        } catch (Exception exception) {
            return null;
        }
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
        return "FUIOU_INGESTION_FAILED";
    }

    static String ackJson(String resultCode, String resultMsg) {
        return "{\"resultCode\":\"" + resultCode + "\",\"resultMsg\":\"" + escape(resultMsg) + "\"}";
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public record CallbackResult(String ackBody, String code, String rawCallbackId,
            String ingestionId, boolean duplicate) {

        static CallbackResult accepted(String rawCallbackId, IngestionReceipt receipt) {
            return new CallbackResult(ackJson(RESULT_OK, MSG_OK), null, rawCallbackId,
                    receipt.ingestionId(), receipt.duplicate());
        }

        static CallbackResult badSignature(String code, String rawCallbackId) {
            return new CallbackResult(ackJson(RESULT_FAIL, MSG_SIGN_FAILED), code, rawCallbackId, null, false);
        }

        static CallbackResult failed(String code, String rawCallbackId) {
            String message = code == null ? "failed" : code;
            return new CallbackResult(ackJson(RESULT_FAIL, message), code, rawCallbackId, null, false);
        }

        public boolean acknowledged() {
            return ackBody != null && ackBody.contains("\"resultCode\":\"000000\"");
        }
    }
}
