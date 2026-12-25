package com.mtx.dataplatform.ingestion.source.meituan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 美团回调验签（MD5）。
 *
 * <p><b>算法条文来源</b>：美团外卖商家开放平台签名指南第 42 页（{@code VERIFIED_OFFICIAL}）：</p>
 * <ol>
 *   <li>除 {@code sig} 外，参数按<b>参数名字母序</b>用 {@code &} 连接；</li>
 *   <li>拼接 {@code 请求URL + "?" + 排序参数串 + consumer_secret}；</li>
 *   <li>UTF-8 MD5，取<b>小写十六进制</b>；</li>
 *   <li>验签按<b>两次解码</b>（先 UTF-8，再解码仍编码着的中文）；</li>
 *   <li>没有值的参数也参与拼接（以 {@code key=} 形式）。</li>
 * </ol>
 *
 * <p><b>证据边界（不得美化，验收报告必须逐字保留）</b>：算法条文为 {@code VERIFIED_OFFICIAL}，
 * 但仓库内 10 份订单族样本的 {@code sig} 均为 {@code REDACTED}，真实 {@code consumer_secret}
 * 为 {@code NOT_AVAILABLE}。因此：</p>
 * <ul>
 *   <li>本类的正确性只由<b>合成密钥</b>测试证明，证据等级 {@code SYNTHETIC_TEST}；</li>
 *   <li>真实美团平台验签为 <b>{@code UNVERIFIED}</b>；</li>
 *   <li>合成测试只能证明「实现与条文自洽」，<b>不能</b>证明「与美团平台一致」。</li>
 * </ul>
 *
 * <p><b>仍未从现有证据确认的细节（不猜测，如实列出）</b>：</p>
 * <ul>
 *   <li>「请求URL」是否包含 scheme、host、端口、以及 query string 之外的部分。本实现使用
 *       服务端配置的绝对 URL（含 scheme 与 host），不信任客户端 {@code Host} 头。</li>
 *   <li>官方条文提到「query 与 form 参数都参与签名」，但回调是 POST form；本实现只对
 *       form 参数签名，query 参数未合并——因为当前没有样本或官方样例展示两者同时存在。</li>
 *   <li>{@code consumer_secret} 是否参与 URL 编码。本实现按原文直接拼接（不编码）。</li>
 * </ul>
 */
public final class MeituanSignatureVerifier {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final String consumerSecret;

    public MeituanSignatureVerifier(String consumerSecret) {
        this.consumerSecret = consumerSecret == null ? "" : consumerSecret;
    }

    /** 是否已配置密钥。未配置时 {@link #verify} 会明确返回 {@link Outcome#NOT_CONFIGURED}。 */
    public boolean configured() {
        return !consumerSecret.isEmpty();
    }

    /**
     * 验签。
     *
     * @param requestUrl 参与签名的绝对请求 URL（来自服务端配置）
     * @param form       已解析的 form
     */
    public Outcome verify(String requestUrl, MeituanFormDecoder.DecodedForm form) {
        if (!configured()) {
            return Outcome.NOT_CONFIGURED;
        }
        String provided = form.text(MeituanFormDecoder.SIGNATURE_PARAMETER);
        // 缺失 sig 与「sig 存在但错误」必须区分，否则无法判定是协议错误还是攻击。
        if (provided == null || provided.isBlank()) {
            return Outcome.SIGNATURE_MISSING;
        }
        String expected = sign(requestUrl, form);
        return constantTimeEquals(expected, provided.trim().toLowerCase(Locale.ROOT))
                ? Outcome.VERIFIED
                : Outcome.REJECTED;
    }

    /**
     * 计算签名，供实现自测与合成测试使用。
     *
     * <p>注意：本方法把 {@code consumer_secret} 拼进明文，因此<b>返回值与中间串都不得写日志</b>。</p>
     */
    public String sign(String requestUrl, MeituanFormDecoder.DecodedForm form) {
        List<Map.Entry<String, String>> signed = new ArrayList<>();
        for (Map.Entry<String, String> pair : form.rawParams()) {
            if (MeituanFormDecoder.SIGNATURE_PARAMETER.equals(pair.getKey())) {
                continue;
            }
            // 官方条文要求两次解码后再参与拼接。
            signed.add(Map.entry(pair.getKey(), MeituanFormDecoder.decodeTwiceForSignature(pair.getValue())));
        }
        // 按参数名排序：必须用原始参数名，不得先重命名。
        signed.sort(Comparator.comparing(Map.Entry::getKey));

        StringBuilder joined = new StringBuilder();
        for (Map.Entry<String, String> pair : signed) {
            if (!joined.isEmpty()) {
                joined.append('&');
            }
            // 空值必须以 "key=" 形式参与，不得跳过。
            joined.append(pair.getKey()).append('=').append(pair.getValue());
        }
        String plain = requestUrl + "?" + joined + consumerSecret;
        return md5Hex(plain);
    }

    private static String md5Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int unsigned = digest[i] & 0xFF;
                out[i * 2] = HEX[unsigned >>> 4];
                out[i * 2 + 1] = HEX[unsigned & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("MD5 is unavailable", exception);
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected.length() != actual.length()) {
            return false;
        }
        int difference = 0;
        for (int i = 0; i < expected.length(); i++) {
            difference |= expected.charAt(i) ^ actual.charAt(i);
        }
        return difference == 0;
    }

    /** 验签结论。{@code NOT_CONFIGURED} 与 {@code SIGNATURE_MISSING} 不可合并为 {@code REJECTED}。 */
    public enum Outcome {
        VERIFIED,
        REJECTED,
        SIGNATURE_MISSING,
        NOT_CONFIGURED
    }
}
