package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.event.IngestionConflictException;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import com.mtx.dataplatform.ingestion.event.IngestionReceipt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 富友支付推送接入编排：原始证据 → 按商户选密钥验签 → 解析 → 映射 → 现有 Ingestion。
 *
 * <p>入口、sourceId 与订单推送隔离。验签算法复用 {@link FuiouSignatureVerifier}。
 * 失败 ACK {@code 999999} 保留可重试语义。验签失败不写 {@code ingestion_record}。</p>
 */
@Service
public class FuiouPaymentCallbackService {

    private static final Logger log = LoggerFactory.getLogger(FuiouPaymentCallbackService.class);
    private static final String PAYLOAD_CONFLICT = "PAYMENT_PAYLOAD_CONFLICT";

    private final FuiouRawCallbackRepository rawCallbacks;
    private final IngestionEventService ingestion;
    private final FuiouPaymentPushParser parser;
    private final FuiouPaymentEventMapper mapper;
    private final ObjectMapper objectMapper;
    private final FuiouPaymentProperties properties;
    private final String requestUrl;

    public FuiouPaymentCallbackService(FuiouRawCallbackRepository rawCallbacks,
            IngestionEventService ingestion,
            FuiouPaymentPushParser parser,
            FuiouPaymentEventMapper mapper,
            ObjectMapper objectMapper,
            FuiouPaymentProperties properties) {
        this.rawCallbacks = rawCallbacks;
        this.ingestion = ingestion;
        this.parser = parser;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.requestUrl = properties.getRequestUrl() == null || properties.getRequestUrl().isBlank()
                ? FuiouPaymentPushParser.CALLBACK_PATH : properties.getRequestUrl().trim();
        if (properties.isRequireSignature() && properties.getCallbackSecret().isBlank()
                && properties.getMerchantSecrets().isEmpty()) {
            log.warn("ingestion.fuiou.payment.callback-secret 未配置：所有富友支付推送将被拒绝"
                    + "（FUIOU_SIGNATURE_NOT_CONFIGURED）。证据等级不得写成真实富友平台验签。");
        }
    }

    public FuiouCallbackService.CallbackResult handle(String contentType, byte[] rawBody) {
        Instant receivedAt = Instant.now();
        if (rawBody == null || rawBody.length == 0) {
            return FuiouCallbackService.CallbackResult.failed("FUIOU_PAYLOAD_EMPTY", null);
        }
        String bodyText = new String(rawBody, StandardCharsets.UTF_8);

        String rawCallbackId = rawCallbacks.insertReceived(new FuiouRawCallbackRepository.ReceivedCallback(
                FuiouPaymentPushParser.SOURCE_ID, null, "payment-store-push", null,
                requestUrl, contentType == null ? "" : contentType, rawBody, sha256(rawBody), receivedAt));

        String evidencePaySsn = parser.bestEffortPaySsn(rawBody);
        String evidenceMchntCd = parser.bestEffortMchntCd(rawBody);
        String secret = properties.secretFor(evidenceMchntCd);
        FuiouSignatureVerifier verifier = new FuiouSignatureVerifier(secret, objectMapper);
        FuiouSignatureVerifier.Outcome signatureOutcome = verifier.verify(bodyText);
        String signatureStatus = switch (signatureOutcome) {
            case VERIFIED -> "VERIFIED";
            case NOT_CONFIGURED -> properties.isRequireSignature() ? "REJECTED" : "SKIPPED";
            default -> "REJECTED";
        };

        if (signatureOutcome == FuiouSignatureVerifier.Outcome.NOT_CONFIGURED && properties.isRequireSignature()) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidencePaySsn, evidenceMchntCd,
                    "FUIOU_SIGNATURE_NOT_CONFIGURED");
            return FuiouCallbackService.CallbackResult.failed("FUIOU_SIGNATURE_NOT_CONFIGURED", rawCallbackId);
        }
        if (signatureOutcome == FuiouSignatureVerifier.Outcome.SIGNATURE_MISSING
                || signatureOutcome == FuiouSignatureVerifier.Outcome.REJECTED) {
            String code = signatureOutcome == FuiouSignatureVerifier.Outcome.SIGNATURE_MISSING
                    ? "FUIOU_SIGNATURE_MISSING" : "FUIOU_SIGNATURE_INVALID";
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidencePaySsn, evidenceMchntCd, code);
            log.warn("富友支付推送验签失败 rawCallbackId={} code={}", rawCallbackId, code);
            return FuiouCallbackService.CallbackResult.badSignature(code, rawCallbackId);
        }

        final FuiouPaymentPushParser.ParsedCallback parsed;
        final JsonNode originalPayment;
        try {
            parsed = parser.parse(rawBody);
            originalPayment = objectMapper.readTree(rawBody);
        } catch (FuiouProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidencePaySsn, evidenceMchntCd, exception.code());
            return FuiouCallbackService.CallbackResult.failed(exception.code(), rawCallbackId);
        } catch (Exception exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), evidencePaySsn, evidenceMchntCd, "FUIOU_PAYLOAD_INVALID_JSON");
            return FuiouCallbackService.CallbackResult.failed("FUIOU_PAYLOAD_INVALID_JSON", rawCallbackId);
        }

        final byte[] payload;
        try {
            ObjectNode mapped = mapper.map(
                    parsed, originalPayment, parsed.occurredAt(),
                    signatureOutcome == FuiouSignatureVerifier.Outcome.NOT_CONFIGURED
                            ? FuiouSignatureVerifier.Outcome.NOT_CONFIGURED
                            : FuiouSignatureVerifier.Outcome.VERIFIED);
            if (signatureOutcome == FuiouSignatureVerifier.Outcome.NOT_CONFIGURED) {
                mapped.put("signatureStatus", "SKIPPED");
            }
            payload = objectMapper.writeValueAsBytes(mapped);
        } catch (JsonProcessingException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(rawBody), parsed.paySsn(), parsed.mchntCd(), "FUIOU_MAPPING_FAILED");
            return FuiouCallbackService.CallbackResult.failed("FUIOU_MAPPING_FAILED", rawCallbackId);
        }

        rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                safeParamsJson(rawBody), parsed.paySsn(), parsed.mchntCd(), null);

        final IngestionReceipt receipt;
        try {
            receipt = ingestion.ingest(
                    FuiouPaymentPushParser.SOURCE_ID, parsed.sourceInstanceId(), parsed.sourceEventId(),
                    BusinessEventType.PAYMENT, parsed.occurredAt(),
                    "application/json; charset=utf-8", "fuiou-payment-" + rawCallbackId, payload);
        } catch (IngestionConflictException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.paySsn(), parsed.mchntCd(), PAYLOAD_CONFLICT);
            log.warn("富友支付推送正文冲突 rawCallbackId={} paySsn={}", rawCallbackId, parsed.paySsn());
            return FuiouCallbackService.CallbackResult.failed(PAYLOAD_CONFLICT, rawCallbackId);
        } catch (RuntimeException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(rawBody), parsed.paySsn(), parsed.mchntCd(), safeCode(exception));
            log.error("富友支付推送进入 Ingestion 失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return FuiouCallbackService.CallbackResult.failed(safeCode(exception), rawCallbackId);
        }

        rawCallbacks.markIngested(rawCallbackId, receipt.ingestionId());
        return FuiouCallbackService.CallbackResult.accepted(rawCallbackId, receipt);
    }

    private String safeParamsJson(byte[] rawBody) {
        try {
            var root = objectMapper.readTree(rawBody);
            if (root == null || !root.isObject()) {
                return null;
            }
            Map<String, String> safe = new LinkedHashMap<>();
            for (String field : new String[] {"paySsn", "payTm", "payState", "mchntCd", "sourcePaySsn"}) {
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
}
