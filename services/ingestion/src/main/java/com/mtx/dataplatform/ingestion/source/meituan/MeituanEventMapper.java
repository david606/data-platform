package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 把已解码的美团 form 映射为平台 Ingestion 所需的内部 JSON object。
 *
 * <p><b>为什么必须映射而不能直接转发 form</b>：{@code IngestionEventService} 只接受
 * {@code application/json} 且要求根是 JSON object。适配器在<b>外部</b>完成 form → JSON
 * 转换后再调用现有服务，因此不需要修改任何 {@code event/} 下的既有类，也不触碰既有契约。</p>
 *
 * <p><b>映射原则（不得越界）</b>：</p>
 * <ul>
 *   <li>原始字段名与原始值<b>原样保留</b>在 {@code fields} 中，不重命名、不覆盖、不补默认值；</li>
 *   <li>只对已验证需要二次解码的字段做解码，其余字段保持 form 解码一次的结果；</li>
 *   <li>{@code reconciliationExtras} 单独处理：它在 {@code poiReceiveDetail} 内层仍是
 *       JSON 字符串，必须再解析一次；空串不得当作 JSON；</li>
 *   <li>解析失败的字段<b>不丢弃原文</b>：原始 form 已先行留存，映射失败只记录状态；</li>
 *   <li>不推断缺失值。样本中未出现的字段结构一律不当作已验证协议。</li>
 * </ul>
 */
public final class MeituanEventMapper {

    /** 平台内部 JSON 的结构版本，便于后续演进时区分。 */
    static final int MAPPING_VERSION = 1;

    /** 内层仍需再次 JSON 解析的字段（位于 poiReceiveDetail 内）。 */
    static final String RECONCILIATION_EXTRAS = "reconciliationExtras";

    private final ObjectMapper mapper;

    public MeituanEventMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 生成平台内部 JSON object。
     *
     * @param type         回调类型
     * @param form         已解码 form
     * @param sourceEventId 适配层生成的稳定事件 ID
     * @param occurredAt   来源事件时间
     * @param signatureOutcome 验签结论（写入证据，不写入任何签名值）
     */
    public ObjectNode map(MeituanNotifyType type, MeituanFormDecoder.DecodedForm form,
            String sourceEventId, Instant occurredAt, MeituanSignatureVerifier.Outcome signatureOutcome) {
        ObjectNode root = mapper.createObjectNode();
        root.put("mappingVersion", MAPPING_VERSION);
        root.put("notifyType", type.officialCode());
        root.put("callbackPath", type.pathSegment());
        root.put("sourceEventId", sourceEventId);
        root.put("occurredAt", occurredAt.toString());
        // 只记录验签结论，不记录 sig 值本身。
        root.put("signatureStatus", signatureOutcome.name());

        ObjectNode fields = root.putObject("fields");
        // TreeMap 保证同一输入产生字节稳定的输出，从而让 payload_sha256 与幂等判定可复现。
        for (Map.Entry<String, String> entry : new TreeMap<>(form.values()).entrySet()) {
            if (MeituanFormDecoder.SIGNATURE_PARAMETER.equals(entry.getKey())) {
                continue;
            }
            fields.put(entry.getKey(), entry.getValue());
        }

        // 嵌套 JSON 字段：单独解析并放入 structured 子对象，解析失败时保留原文并在 errors 中登记。
        ObjectNode structured = root.putObject("structured");
        Map<String, String> errors = new LinkedHashMap<>();
        for (String name : MeituanFormDecoder.DOUBLE_DECODED_JSON_FIELDS) {
            String value = form.text(name);
            if (value == null) {
                continue;
            }
            parseJsonField(name, value, structured, errors);
        }

        // reconciliationExtras 位于 poiReceiveDetail 内层，单独再解析一次。
        if (structured.has("poiReceiveDetail") && structured.get("poiReceiveDetail").isObject()) {
            ObjectNode detail = (ObjectNode) structured.get("poiReceiveDetail");
            String extras = detail.path(RECONCILIATION_EXTRAS).isTextual()
                    ? detail.get(RECONCILIATION_EXTRAS).asText() : null;
            if (extras != null) {
                parseNestedExtras(extras, detail, errors);
            }
        }

        if (!errors.isEmpty()) {
            ObjectNode errorNode = root.putObject("mappingErrors");
            errors.forEach(errorNode::put);
        }
        return root;
    }

    private void parseJsonField(String name, String value, ObjectNode structured, Map<String, String> errors) {
        // 空字符串不是 JSON，也不是空数组：必须原样保留并显式记录，不得静默当默认值。
        if (value.isBlank()) {
            errors.put(name, "EMPTY_VALUE");
            return;
        }
        try {
            JsonNode parsed = mapper.readTree(value);
            if (parsed == null) {
                errors.put(name, "EMPTY_VALUE");
                return;
            }
            structured.set(name, parsed);
        } catch (JsonProcessingException exception) {
            errors.put(name, "INVALID_JSON");
        }
    }

    private void parseNestedExtras(String extras, ObjectNode detail, Map<String, String> errors) {
        if (extras.isBlank()) {
            errors.put(RECONCILIATION_EXTRAS, "EMPTY_VALUE");
            return;
        }
        try {
            JsonNode parsed = mapper.readTree(extras);
            if (parsed == null || !parsed.isObject()) {
                // 官方把该字段定义为「内含 JSON」的对象；数组或标量属于形态不符。
                errors.put(RECONCILIATION_EXTRAS, "INVALID_JSON");
                return;
            }
            detail.set(RECONCILIATION_EXTRAS, parsed);
        } catch (JsonProcessingException exception) {
            errors.put(RECONCILIATION_EXTRAS, "INVALID_JSON");
        }
    }

    /**
     * 生成稳定的事件 ID。
     *
     * <p><b>为什么不能直接用美团 {@code timestamp}</b>：平台幂等键依赖 {@code sourceEventId}，
     * 但官方未写明重试时 {@code timestamp} 是否稳定（{@code UNVERIFIED}）。若不稳定，
     * 同一回调的重试会产生新的 {@code ingestion_record} 行。</p>
     *
     * <p>本实现按 P1 §5.8 的要求在适配层增加第二道幂等：用「业务自然键 + 回调类型 + 来源时间」
     * 组成稳定值。这<b>不改变</b>平台幂等键语义，只让传入的值更稳定。</p>
     *
     * <p>限制（如实记录）：若美团在重试时既改变 {@code timestamp} 又重复投递，本方案仍会产生
     * 两条记录。真正的去重需要官方稳定事件 ID，当前 {@code NOT_AVAILABLE}。</p>
     */
    static String sourceEventId(MeituanNotifyType type, MeituanFormDecoder.DecodedForm form) {
        String businessKey = businessKey(type, form);
        String timestamp = form.text("timestamp");
        String notifyType = form.text("notify_type");
        String discriminator = notifyType == null || notifyType.isBlank() ? type.officialCode() : notifyType;
        return businessKey + ":" + discriminator + ":" + timestamp;
    }

    /** 业务自然键：订单类为 {@code order_id}，退款类为 {@code refund_id}。 */
    static String businessKey(MeituanNotifyType type, MeituanFormDecoder.DecodedForm form) {
        String key = type.source() == MeituanNotifyType.MeituanSource.REFUND
                ? form.text("refund_id") : form.text("order_id");
        if (key == null || key.isBlank()) {
            throw new MeituanProtocolException("MEITUAN_BUSINESS_KEY_MISSING");
        }
        return key.trim();
    }

    /**
     * 尽力提取业务键，字段缺失时返回 {@code null} 而不抛异常。
     *
     * <p>用途：验签失败时仍需要把原始证据索引到订单 / 退款单，便于运营排查「哪一笔回调没通过验签」。
     * 此时数据<b>尚未被信任</b>，因此该值只用于证据检索，{@code signature_status} 会同时标记
     * {@code REJECTED}，不得据此产生任何业务事实。</p>
     */
    static String bestEffortBusinessKey(MeituanNotifyType type, MeituanFormDecoder.DecodedForm form) {
        String key = type.source() == MeituanNotifyType.MeituanSource.REFUND
                ? form.text("refund_id") : form.text("order_id");
        return key == null || key.isBlank() ? null : key.trim();
    }

    /** 尽力提取来源实例标识，字段缺失时返回 {@code null}。理由同 {@link #bestEffortBusinessKey}。 */
    static String bestEffortSourceInstanceId(MeituanFormDecoder.DecodedForm form) {
        String appId = form.text("app_id");
        String poiCode = form.text("app_poi_code");
        if (appId == null || appId.isBlank() || poiCode == null || poiCode.isBlank()) {
            return null;
        }
        return appId.trim() + "-" + poiCode.trim();
    }

    /** 来源事件时间：优先 {@code timestamp}，退款类回退到 {@code ctime}。 */
    static Instant occurredAt(MeituanNotifyType type, MeituanFormDecoder.DecodedForm form) {
        String raw = form.text("timestamp");
        if (raw == null || raw.isBlank()) {
            raw = form.text("ctime");
        }
        if (raw == null || raw.isBlank()) {
            throw new MeituanProtocolException("MEITUAN_FIELD_MISSING:timestamp");
        }
        try {
            return Instant.ofEpochSecond(Long.parseLong(raw.trim()));
        } catch (NumberFormatException | DateTimeParseException exception) {
            throw new MeituanProtocolException("MEITUAN_FIELD_TYPE_MISMATCH:timestamp", exception);
        }
    }

    /**
     * 来源实例标识：{@code app_id} + {@code app_poi_code}。
     *
     * <p>为什么用组合而不是单个字段：同一 {@code app_id} 下可以有多个门店，
     * 平台幂等键包含 {@code source_instance_id}，用组合才能把不同门店的同号订单分开。</p>
     */
    static String sourceInstanceId(MeituanFormDecoder.DecodedForm form) {
        String appId = form.text("app_id");
        String poiCode = form.text("app_poi_code");
        if (appId == null || appId.isBlank() || poiCode == null || poiCode.isBlank()) {
            throw new MeituanProtocolException("MEITUAN_SOURCE_INSTANCE_MISSING");
        }
        return appId.trim() + "-" + poiCode.trim();
    }
}