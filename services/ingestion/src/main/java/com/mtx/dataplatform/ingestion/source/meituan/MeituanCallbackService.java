package com.mtx.dataplatform.ingestion.source.meituan;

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
import java.util.Map;
/**
 * 美团回调接入的编排服务：原始留存 → 验签 → 类型识别 → 字段校验 → 映射 → 现有 Ingestion。
 *
 * <p><b>顺序约束（关键）</b>：只有 {@link IngestionEventService#ingest} 成功提交后，才允许向
 * 美团返回 {@code {"data":"ok"}}。{@code IngestionEventService} 在同一事务内写
 * {@code ingestion_record} 与 {@code ingestion_event_outbox}，因此「已 ACK 但消息丢失」
 * 在当前设计中不会发生。</p>
 *
 * <p><b>不绕过 Ingestion</b>：本类不直接写 Kafka、不直接写 {@code ingestion_record}，
 * 只调用既有 {@code IngestionEventService}。原始证据表是<b>额外的</b>证据留存，
 * 不替代也不并行于平台的消息持久化与发布机制。</p>
 *
 * <p><b>失败语义</b>：验签失败返回 {@code {"data":"fail"}} 而不是 5xx。原因是美团只看响应体的
 * {@code data} 字段，返回 5xx 会触发重试风暴（P1 §10 R1）。所有失败路径都不产生 Ingestion 记录。</p>
 */
@Service
public class MeituanCallbackService {

    private static final Logger log = LoggerFactory.getLogger(MeituanCallbackService.class);

    /** 美团要求的成功 ACK 体。只返回 HTTP 200 或 {@code {"message":"ok"}} 不算成功。 */
    static final String ACK_OK = "{\"data\":\"ok\"}";
    static final String ACK_FAIL = "{\"data\":\"fail\"}";

    private final MeituanRawCallbackRepository rawCallbacks;
    private final IngestionEventService ingestion;
    private final MeituanEventMapper mapper;
    private final ObjectMapper objectMapper;
    private final MeituanSignatureVerifier verifier;
    private final String requestUrl;
    private final boolean requireSignature;

    public MeituanCallbackService(MeituanRawCallbackRepository rawCallbacks,
            IngestionEventService ingestion,
            MeituanEventMapper mapper,
            ObjectMapper objectMapper,
            @Value("${ingestion.meituan.consumer-secret:}") String consumerSecret,
            @Value("${ingestion.meituan.request-url:}") String requestUrl,
            @Value("${ingestion.meituan.require-signature:true}") boolean requireSignature) {
        this.rawCallbacks = rawCallbacks;
        this.ingestion = ingestion;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.verifier = new MeituanSignatureVerifier(consumerSecret);
        this.requestUrl = requestUrl == null ? "" : requestUrl.trim();
        this.requireSignature = requireSignature;
        if (requireSignature && !verifier.configured()) {
            // 失败关闭：默认必须验签。缺少密钥时不能静默放行，否则会把「未验证」伪装成「已验证」。
            log.warn("ingestion.meituan.consumer-secret 未配置：所有美团回调将被拒绝（MEITUAN_SIGNATURE_NOT_CONFIGURED）。"
                    + "如仅在本地联调且明确接受不验签，可设置 ingestion.meituan.require-signature=false，"
                    + "此时证据等级为 SKIPPED，不得作为真实平台验签证据。");
        }
    }

    /**
     * 处理一次回调。
     *
     * @param pathSegment 回调 URL 路径段（如 {@code order-status}）
     * @param contentType 原始 Content-Type
     * @param rawBody     原始请求体字节
     */
    public CallbackResult handle(String pathSegment, String contentType, byte[] rawBody) {
        Instant receivedAt = Instant.now();

        // ① 先识别类型：类型决定 sourceId，也决定原始证据的归属。未知路径不落库也不 ACK。
        final MeituanNotifyType type;
        try {
            type = MeituanNotifyType.fromPathSegment(pathSegment);
        } catch (MeituanProtocolException exception) {
            log.warn("拒绝未知美团回调路径 pathSegment={} code={}", pathSegment, exception.code());
            return CallbackResult.rejected(exception.code(), null);
        }

        if (!isFormContentType(contentType)) {
            return CallbackResult.rejected("MEITUAN_CONTENT_TYPE_UNSUPPORTED", null);
        }

        // ② 原始留存先提交：解析或验签失败都不能丢原始证据。
        String rawCallbackId = rawCallbacks.insertReceived(new MeituanRawCallbackRepository.ReceivedCallback(
                type.source().sourceId(), null, type.officialCode(), null,
                requestUrl, contentType == null ? "" : contentType, rawBody, sha256(rawBody), receivedAt));

        // ③ 解析 form
        final MeituanFormDecoder.DecodedForm form;
        try {
            form = MeituanFormDecoder.decode(rawBody);
        } catch (MeituanProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, null, "SKIPPED", "PARSE_FAILED", null, null, null,
                    exception.code());
            return CallbackResult.rejected(exception.code(), rawCallbackId);
        }

        // ④ 验签
        MeituanSignatureVerifier.Outcome signature = verifier.verify(requestUrl, form);
        String signatureStatus = switch (signature) {
            case VERIFIED -> "VERIFIED";
            case NOT_CONFIGURED -> requireSignature ? "REJECTED" : "SKIPPED";
            default -> "REJECTED";
        };
        // 验签失败时数据尚未被信任，但仍尽力索引业务键，便于按订单排查失败回调。
        String evidenceBusinessKey = MeituanEventMapper.bestEffortBusinessKey(type, form);
        String evidenceInstanceId = MeituanEventMapper.bestEffortSourceInstanceId(form);

        if (signature == MeituanSignatureVerifier.Outcome.NOT_CONFIGURED && requireSignature) {
            rawCallbacks.markOutcome(rawCallbackId, signature, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBusinessKey, evidenceInstanceId,
                    "MEITUAN_SIGNATURE_NOT_CONFIGURED");
            return CallbackResult.rejected("MEITUAN_SIGNATURE_NOT_CONFIGURED", rawCallbackId);
        }
        if (signature == MeituanSignatureVerifier.Outcome.SIGNATURE_MISSING
                || signature == MeituanSignatureVerifier.Outcome.REJECTED) {
            String code = signature == MeituanSignatureVerifier.Outcome.SIGNATURE_MISSING
                    ? "MEITUAN_SIGNATURE_MISSING" : "MEITUAN_SIGNATURE_INVALID";
            rawCallbacks.markOutcome(rawCallbackId, signature, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBusinessKey, evidenceInstanceId, code);
            // 不记录任何签名值，只记录结论。
            log.warn("美团回调验签失败 rawCallbackId={} notifyType={} code={}",
                    rawCallbackId, type.officialCode(), code);
            return CallbackResult.rejected(code, rawCallbackId);
        }

        // ⑤ 字段校验 + 业务键提取
        final String businessKey;
        final String sourceInstanceId;
        final Instant occurredAt;
        final String sourceEventId;
        try {
            type.requireFields(form);
            businessKey = MeituanEventMapper.businessKey(type, form);
            sourceInstanceId = MeituanEventMapper.sourceInstanceId(form);
            occurredAt = MeituanEventMapper.occurredAt(type, form);
            sourceEventId = MeituanEventMapper.sourceEventId(type, form);
        } catch (MeituanProtocolException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signature, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), evidenceBusinessKey, evidenceInstanceId, exception.code());
            return CallbackResult.rejected(exception.code(), rawCallbackId);
        }

        // ⑥ 映射为平台内部 JSON
        final byte[] payload;
        try {
            ObjectNode mapped = mapper.map(type, form, sourceEventId, occurredAt, signature);
            payload = objectMapper.writeValueAsBytes(mapped);
        } catch (JsonProcessingException exception) {
            rawCallbacks.markOutcome(rawCallbackId, signature, signatureStatus, "PARSE_FAILED",
                    safeParamsJson(form), businessKey, sourceInstanceId, "MEITUAN_MAPPING_FAILED");
            return CallbackResult.rejected("MEITUAN_MAPPING_FAILED", rawCallbackId);
        }

        rawCallbacks.markOutcome(rawCallbackId, signature, signatureStatus, "PARSED",
                safeParamsJson(form), businessKey, sourceInstanceId, null);

        // ⑦ 交给现有 Ingestion 事务（原始留存 + Outbox 同事务）
        final IngestionReceipt receipt;
        try {
            receipt = ingestion.ingest(type.source().sourceId(), sourceInstanceId, sourceEventId,
                    BusinessEventType.valueOf(type.source().businessEventType()), occurredAt,
                    "application/json; charset=utf-8", "meituan-" + rawCallbackId, payload);
        } catch (RuntimeException exception) {
            // Ingestion 失败不得 ACK，让美团重试；原始证据已留存，可据此复盘。
            rawCallbacks.markOutcome(rawCallbackId, signature, signatureStatus, "PARSED",
                    safeParamsJson(form), businessKey, sourceInstanceId, safeCode(exception));
            log.error("美团回调进入 Ingestion 失败 rawCallbackId={} notifyType={} sourceEventId={}",
                    rawCallbackId, type.officialCode(), sourceEventId, exception);
            return CallbackResult.ingestionFailed(rawCallbackId, safeCode(exception));
        }

        // ⑧ 只有 Ingestion 提交成功后才回填并 ACK
        rawCallbacks.markIngested(rawCallbackId, receipt.ingestionId());
        return CallbackResult.accepted(rawCallbackId, receipt);
    }

    /**
     * 序列化 form 参数用于证据留存，{@code sig} 置空。
     *
     * <p>为什么置空：签名值不得入库、不得写日志。原始 {@code raw_body} 仍完整保留。</p>
     */
    private String safeParamsJson(MeituanFormDecoder.DecodedForm form) {
        Map<String, String> safe = new java.util.TreeMap<>();
        form.values().forEach((name, value) -> safe.put(name,
                MeituanFormDecoder.SIGNATURE_PARAMETER.equals(name) ? "" : value));
        try {
            return objectMapper.writeValueAsString(safe);
        } catch (JsonProcessingException exception) {
            return null;
        }
    }

    private static boolean isFormContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
        return "application/x-www-form-urlencoded".equals(mediaType);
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
        return "MEITUAN_INGESTION_FAILED";
    }

    /**
     * 一次回调的处理结果。
     *
     * @param ackBody 响应体；只有 {@link #ACK_OK} 表示成功
     * @param code    稳定错误码，成功时为 {@code null}
     */
    public record CallbackResult(String ackBody, String code, String rawCallbackId,
            String ingestionId, boolean duplicate) {

        static CallbackResult accepted(String rawCallbackId, IngestionReceipt receipt) {
            return new CallbackResult(ACK_OK, null, rawCallbackId, receipt.ingestionId(), receipt.duplicate());
        }

        static CallbackResult rejected(String code, String rawCallbackId) {
            return new CallbackResult(ACK_FAIL, code, rawCallbackId, null, false);
        }

        static CallbackResult ingestionFailed(String rawCallbackId, String code) {
            return new CallbackResult(ACK_FAIL, code, rawCallbackId, null, false);
        }

        public boolean acknowledged() {
            return ACK_OK.equals(ackBody);
        }
    }

    /** 供诊断使用：当前是否具备验签能力（不暴露密钥）。 */
    public boolean signatureConfigured() {
        return verifier.configured();
    }
}
