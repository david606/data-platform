package com.mtx.dataplatform.ingestion.source.jd;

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
 * 京东 newOrder 接入编排：原始 Form 字节 → 验签 / 可选 AES → 解析 → 现有 Ingestion。
 *
 * <p>成功 ACK {@code code=0} 只在 {@link IngestionEventService#ingest} 提交之后返回。
 * 验签失败按旧系统返回成功 ACK，且不写入 {@code ingestion_record}。
 * 其它处理失败返回 {@code code=-10000}，不得伪装成成功。</p>
 */
@Service
public class JdCallbackService {

    private static final Logger log = LoggerFactory.getLogger(JdCallbackService.class);

    static final String CODE_OK = "0";
    static final String CODE_RETRY = "-10000";
    static final String MSG_OK = "success";
    static final String MSG_RETRY = "business retry";

    private final JdRawCallbackRepository rawCallbacks;
    private final IngestionEventService ingestion;
    private final JdNewOrderParser parser;
    private final JdEventMapper mapper;
    private final ObjectMapper objectMapper;
    private final JdSignatureVerifier verifier;
    private final String requestUrl;
    private final boolean requireSignature;

    public JdCallbackService(JdRawCallbackRepository rawCallbacks,
            IngestionEventService ingestion,
            JdNewOrderParser parser,
            JdEventMapper mapper,
            ObjectMapper objectMapper,
            @Value("${ingestion.jd.app-secret:}") String appSecret,
            @Value("${ingestion.jd.app-key:}") String appKey,
            @Value("${ingestion.jd.request-url:}") String requestUrl,
            @Value("${ingestion.jd.require-signature:true}") boolean requireSignature) {
        this.rawCallbacks = rawCallbacks;
        this.ingestion = ingestion;
        this.parser = parser;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.verifier = new JdSignatureVerifier(appSecret, appKey);
        this.requestUrl = requestUrl == null || requestUrl.isBlank()
                ? JdNewOrderParser.CALLBACK_PATH : requestUrl.trim();
        this.requireSignature = requireSignature;
        if (requireSignature && !verifier.configured()) {
            log.warn("ingestion.jd.app-secret 未配置：所有京东 newOrder 将被拒绝"
                    + "（JD_SIGNATURE_NOT_CONFIGURED）。证据等级不得写成真实京东平台验签。");
        }
    }

    public CallbackResult handleUnsupported(String messageType, String contentType, byte[] rawBody) {
        Instant receivedAt = Instant.now();
        if (rawBody == null || rawBody.length == 0) {
            return CallbackResult.retry("JD_PAYLOAD_EMPTY", null);
        }
        String rawCallbackId = rawCallbacks.insertReceived(new JdRawCallbackRepository.ReceivedCallback(
                JdNewOrderParser.SOURCE_ID, null, messageType, null,
                "/jd/djsw/" + messageType, contentType == null ? "" : contentType, rawBody,
                sha256(rawBody), receivedAt));
        rawCallbacks.markOutcome(rawCallbackId, "SKIPPED", "PARSE_FAILED", null, null, null,
                "JD_MESSAGE_TYPE_UNSUPPORTED:" + messageType);
        return CallbackResult.retry("JD_MESSAGE_TYPE_UNSUPPORTED:" + messageType, rawCallbackId);
    }

    public CallbackResult handle(String messageType, String contentType, byte[] rawBody) {
        Instant receivedAt = Instant.now();
        if (rawBody == null || rawBody.length == 0) {
            return CallbackResult.retry("JD_PAYLOAD_EMPTY", null);
        }
        if (!JdNewOrderParser.MESSAGE_TYPE.equals(messageType)) {
            return handleUnsupported(messageType, contentType, rawBody);
        }

        String rawCallbackId = rawCallbacks.insertReceived(new JdRawCallbackRepository.ReceivedCallback(
                JdNewOrderParser.SOURCE_ID, null, JdNewOrderParser.MESSAGE_TYPE, null,
                requestUrl, contentType == null ? "" : contentType, rawBody, sha256(rawBody), receivedAt));

        final JdFormDecoder.DecodedForm form;
        try {
            form = JdFormDecoder.decode(rawBody);
        } catch (JdProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, "REJECTED", "PARSE_FAILED",
                    null, null, null, exception.code());
            return CallbackResult.retry(exception.code(), rawCallbackId);
        }

        JdSignatureVerifier.Verification verification = verifier.verify(form);
        String signatureStatus = switch (verification.outcome()) {
            case VERIFIED -> "VERIFIED";
            case NOT_CONFIGURED -> requireSignature ? "REJECTED" : "SKIPPED";
            default -> "REJECTED";
        };
        String evidenceBillId = parser.bestEffortBillId(verification.paramJson());
        String evidenceAppKey = form.text(JdFormDecoder.APP_KEY_PARAMETER);

        if (verification.outcome() == JdSignatureVerifier.Outcome.NOT_CONFIGURED && requireSignature) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBillId, evidenceAppKey, "JD_SIGNATURE_NOT_CONFIGURED");
            return CallbackResult.retry("JD_SIGNATURE_NOT_CONFIGURED", rawCallbackId);
        }
        if (verification.outcome() == JdSignatureVerifier.Outcome.SIGNATURE_MISSING
                || verification.outcome() == JdSignatureVerifier.Outcome.REJECTED) {
            String code = verification.outcome() == JdSignatureVerifier.Outcome.SIGNATURE_MISSING
                    ? "JD_SIGNATURE_MISSING" : "JD_SIGNATURE_INVALID";
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBillId, evidenceAppKey, code);
            log.warn("京东 newOrder 验签失败 rawCallbackId={} code={}；按旧系统返回成功 ACK 且不写 ingestion_record",
                    rawCallbackId, code);
            return CallbackResult.badSignature(code, rawCallbackId);
        }

        final JdNewOrderParser.ParsedCallback parsed;
        final JsonNode originalParam;
        try {
            parsed = parser.parse(
                    messageType,
                    form.text(JdFormDecoder.APP_KEY_PARAMETER),
                    form.text(JdFormDecoder.SIGN_PARAMETER),
                    verification.paramJson(),
                    verification.encrypted());
            originalParam = objectMapper.readTree(verification.paramJson());
        } catch (JdProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBillId, evidenceAppKey, exception.code());
            return CallbackResult.retry(exception.code(), rawCallbackId);
        } catch (Exception exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBillId, evidenceAppKey, "JD_PARAM_JSON_INVALID");
            return CallbackResult.retry("JD_PARAM_JSON_INVALID", rawCallbackId);
        }

        final byte[] payload;
        try {
            ObjectNode mapped = mapper.map(
                    parsed, originalParam, parsed.occurredAt(),
                    verification.outcome() == JdSignatureVerifier.Outcome.NOT_CONFIGURED
                            ? JdSignatureVerifier.Outcome.NOT_CONFIGURED
                            : JdSignatureVerifier.Outcome.VERIFIED);
            if (verification.outcome() == JdSignatureVerifier.Outcome.NOT_CONFIGURED) {
                mapped.put("signatureStatus", "SKIPPED");
            }
            payload = objectMapper.writeValueAsBytes(mapped);
        } catch (JsonProcessingException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), parsed.billId(), parsed.appKey(), "JD_MAPPING_FAILED");
            return CallbackResult.retry("JD_MAPPING_FAILED", rawCallbackId);
        }

        rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                safeParamsJson(form), parsed.billId(), parsed.appKey(), null);

        final IngestionReceipt receipt;
        try {
            receipt = ingestion.ingest(
                    JdNewOrderParser.SOURCE_ID, parsed.sourceInstanceId(), parsed.sourceEventId(),
                    BusinessEventType.ORDER, parsed.occurredAt(),
                    "application/json; charset=utf-8", "jd-" + rawCallbackId, payload);
        } catch (RuntimeException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signatureStatus, "PARSED",
                    safeParamsJson(form), parsed.billId(), parsed.appKey(), safeCode(exception));
            log.error("京东 newOrder 进入 Ingestion 失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return CallbackResult.retry(safeCode(exception), rawCallbackId);
        }

        try {
            byte[] queryPayload = objectMapper.writeValueAsBytes(
                    mapper.mapQueryTask(parsed, parsed.sourceEventId()));
            ingestion.ingest(
                    JdNewOrderParser.QUERY_SOURCE_ID, parsed.sourceInstanceId(), parsed.sourceEventId(),
                    BusinessEventType.ORDER, parsed.occurredAt(),
                    "application/json; charset=utf-8", "jd-query-" + rawCallbackId, queryPayload);
        } catch (JsonProcessingException | RuntimeException exception) {
            log.error("京东订单详情查询任务入站失败 rawCallbackId={} sourceEventId={}",
                    rawCallbackId, parsed.sourceEventId(), exception);
            return CallbackResult.retry(exception instanceof RuntimeException runtime
                    ? safeCode(runtime) : "JD_QUERY_TASK_INGESTION_FAILED", rawCallbackId);
        }

        rawCallbacks.markIngested(rawCallbackId, receipt.ingestionId());
        return CallbackResult.accepted(rawCallbackId, receipt);
    }

    private String safeParamsJson(JdFormDecoder.DecodedForm form) {
        try {
            Map<String, String> safe = new LinkedHashMap<>();
            for (String field : new String[] {
                    JdFormDecoder.APP_KEY_PARAMETER, JdFormDecoder.PARAM_JSON}) {
                String value = form.text(field);
                if (value != null) {
                    safe.put(field, value);
                }
            }
            if (form.contains(JdFormDecoder.ENCRYPT_PARAM_JSON)) {
                safe.put(JdFormDecoder.ENCRYPT_PARAM_JSON, "");
            }
            safe.put(JdFormDecoder.SIGN_PARAMETER, "");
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
        return "JD_INGESTION_FAILED";
    }

    static String ackJson(String code, String msg) {
        return "{\"code\":\"" + escape(code) + "\",\"msg\":\"" + escape(msg) + "\",\"data\":\"\"}";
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
            return new CallbackResult(ackJson(CODE_OK, MSG_OK), null, rawCallbackId,
                    receipt.ingestionId(), receipt.duplicate());
        }

        static CallbackResult badSignature(String code, String rawCallbackId) {
            return new CallbackResult(ackJson(CODE_OK, MSG_OK), code, rawCallbackId, null, false);
        }

        static CallbackResult retry(String code, String rawCallbackId) {
            return new CallbackResult(ackJson(CODE_RETRY, MSG_RETRY), code, rawCallbackId, null, false);
        }

        public boolean acknowledged() {
            return ackBody != null && ackBody.contains("\"code\":\"0\"");
        }
    }
}
