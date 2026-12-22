package com.mtx.dataplatform.ingestion.source.meituan;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 美团回调 form 的解析与「按字段白名单」的二次解码。
 *
 * <p><b>为什么需要专门的解码器（本类存在的唯一理由）</b>：美团把复杂对象放在 form 字段值里，
 * 并且<b>对整段 JSON 又做了一次百分号编码</b>。因此不同字段需要的解码次数不同：</p>
 *
 * <ul>
 *   <li>标量字段（{@code wm_poi_name}、{@code total}、{@code status} 等）：form 解码一次即可。
 *       对它们再解一次会把内容破坏（例如值里含字面量 {@code %} 时）。</li>
 *   <li>嵌套 JSON 字段：需要解两次，第二次解码后才是合法 JSON。</li>
 *   <li>{@code reconciliationExtras}：解两次后仍是 JSON <b>字符串</b>，还要再 {@code json.loads} 一次，
 *       由 {@link MeituanEventMapper} 单独处理。</li>
 * </ul>
 *
 * <p><b>两次解码必须用两种不同的规则</b>（实测踩点，不能合并成一个 {@code URLDecoder}）：</p>
 * <ol>
 *   <li>第一次是标准 form 解码：{@code +} 表示空格。</li>
 *   <li>第二次<b>只能解百分号，不能把 {@code +} 当空格</b>。样本 {@code wmAppOrderFoods} 中
 *       {@code tagName} 的原始字节是 {@code %2B}，第一次解码后变成字面量 {@code +}；
 *       若第二次仍按 form 规则处理，{@code "🥇招牌+🥇破包"} 会被改成 {@code "🥇招牌 🥇破包"}，
 *       属于静默数据损坏。</li>
 * </ol>
 *
 * <p>本类只负责「编码 → 文本」，不做 JSON 解析、不改字段名、不做业务映射。</p>
 */
public final class MeituanFormDecoder {

    /** 签名参数名。其值不得入库、不得写日志。 */
    public static final String SIGNATURE_PARAMETER = "sig";

    /**
     * 需要二次解码、且二次解码后是 JSON 的字段（按字段名白名单，非通用规则）。
     *
     * <p>依据：{@code docs/integration/samples/meituan} 下 12 份脱敏样本实测。</p>
     */
    static final Set<String> DOUBLE_DECODED_JSON_FIELDS = Set.of(
            "poiReceiveDetail",
            "wmAppOrderFoods",
            "activity",
            "food",
            "order_tag_list",
            "incmp_modules",
            "fetch_pictures",
            "delivery_pictures");

    /**
     * 需要二次解码、但二次解码后仍是纯文本的字段。
     *
     * <p><b>与 P1 §5.5 表格的偏差（本轮实测纠正，必须记录）</b>：P1 把 {@code reason}
     * 归入「只解一次」的标量组，但两份退款样本里 {@code reason} 的原始值是
     * {@code %25E5%25B0%2591%25E9%2580%2581%25E9%2594%2599%25E9%2580%2581}；
     * form 解码一次后仍是 {@code %E5%B0%91...}，必须再解一次才得到 {@code 少送错送}。
     * 样本证据优先于文档表格，故纳入本名单。</p>
     */
    static final Set<String> DOUBLE_DECODED_TEXT_FIELDS = Set.of("reason");

    private MeituanFormDecoder() {
    }

    /**
     * 解析原始请求体。
     *
     * @param body 原始 form 字节（未经任何解码）
     * @return 同时保留「原始值」与「按白名单解码后的值」的视图
     * @throws MeituanProtocolException 请求体不是合法 UTF-8、参数重复或百分号转义非法
     */
    public static DecodedForm decode(byte[] body) {
        String text = decodeUtf8(body);
        List<Map.Entry<String, String>> rawPairs = parseRawPairs(text);
        Map<String, String> decoded = new LinkedHashMap<>();
        for (Map.Entry<String, String> pair : rawPairs) {
            decoded.put(pair.getKey(), decodeField(pair.getKey(), pair.getValue()));
        }
        return new DecodedForm(List.copyOf(rawPairs), Collections.unmodifiableMap(decoded));
    }

    /** 按字段名决定解码次数；白名单外的字段只解一次。 */
    static String decodeField(String name, String rawValue) {
        if (DOUBLE_DECODED_JSON_FIELDS.contains(name) || DOUBLE_DECODED_TEXT_FIELDS.contains(name)) {
            return percentDecode(percentDecode(rawValue, true), false);
        }
        return percentDecode(rawValue, true);
    }

    /** 供验签使用：官方条文要求「两次解码」后参与拼接。 */
    static String decodeTwiceForSignature(String rawValue) {
        return percentDecode(percentDecode(rawValue, true), false);
    }

    private static List<Map.Entry<String, String>> parseRawPairs(String body) {
        List<Map.Entry<String, String>> pairs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int start = 0;
        while (start <= body.length()) {
            int end = body.indexOf('&', start);
            if (end < 0) {
                end = body.length();
            }
            if (end > start) {
                String segment = body.substring(start, end);
                int equals = segment.indexOf('=');
                // 无 '=' 的片段无法判定是参数名还是损坏数据，明确失败而不是猜。
                if (equals < 0) {
                    throw new MeituanProtocolException("MEITUAN_FORM_SEGMENT_INVALID");
                }
                String name = percentDecode(segment.substring(0, equals), true);
                if (name.isEmpty()) {
                    throw new MeituanProtocolException("MEITUAN_FORM_PARAMETER_NAME_EMPTY");
                }
                // 重复参数会让「按名排序后拼接」的签名语义变得不确定，必须拒绝。
                if (!seen.add(name)) {
                    throw new MeituanProtocolException("MEITUAN_FORM_DUPLICATE_PARAMETER");
                }
                pairs.add(Map.entry(name, segment.substring(equals + 1)));
            }
            start = end + 1;
        }
        if (pairs.isEmpty()) {
            throw new MeituanProtocolException("MEITUAN_FORM_EMPTY");
        }
        return pairs;
    }

    private static String decodeUtf8(byte[] body) {
        if (body == null || body.length == 0) {
            throw new MeituanProtocolException("MEITUAN_FORM_EMPTY");
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException exception) {
            throw new MeituanProtocolException("MEITUAN_FORM_ENCODING_INVALID", exception);
        }
    }

    /**
     * 百分号解码。
     *
     * @param plusAsSpace 是否把 {@code +} 解释为空格。第一次 form 解码为 {@code true}，
     *                    第二次解码必须为 {@code false}（见类注释）
     */
    static String percentDecode(String value, boolean plusAsSpace) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(value.length());
        int index = 0;
        while (index < value.length()) {
            char current = value.charAt(index);
            if (current == '%') {
                if (index + 2 >= value.length()) {
                    throw new MeituanProtocolException("MEITUAN_FORM_ESCAPE_INVALID");
                }
                int high = Character.digit(value.charAt(index + 1), 16);
                int low = Character.digit(value.charAt(index + 2), 16);
                if (high < 0 || low < 0) {
                    throw new MeituanProtocolException("MEITUAN_FORM_ESCAPE_INVALID");
                }
                out.write((high << 4) | low);
                index += 3;
                continue;
            }
            if (current == '+' && plusAsSpace) {
                out.write(' ');
                index++;
                continue;
            }
            // 未编码字符按 UTF-8 原样写回；代理对必须整体处理，否则会写出半个字符。
            int codePoint = value.codePointAt(index);
            byte[] encoded = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
            out.write(encoded, 0, encoded.length);
            index += Character.charCount(codePoint);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * 解析结果视图。
     *
     * @param rawParams 参数名 → <b>原始未解码</b>值（顺序与请求体一致，供验签按名排序拼接）
     * @param values    参数名 → 按白名单解码后的文本
     */
    public record DecodedForm(List<Map.Entry<String, String>> rawParams, Map<String, String> values) {

        /** 解码后的文本；字段缺失返回 {@code null}。空字符串与缺失严格区分。 */
        public String text(String name) {
            return values.get(name);
        }

        public boolean contains(String name) {
            return values.containsKey(name);
        }

        /** 原始未解码值；字段缺失返回 {@code null}。 */
        public String raw(String name) {
            for (Map.Entry<String, String> pair : rawParams) {
                if (pair.getKey().equals(name)) {
                    return pair.getValue();
                }
            }
            return null;
        }
    }
}
