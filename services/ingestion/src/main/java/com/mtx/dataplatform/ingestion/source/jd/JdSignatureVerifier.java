package com.mtx.dataplatform.ingestion.source.jd;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 京东回调 MD5 验签。
 *
 * <p>算法来源旧系统 {@code JdCallbackSignatureVerifier}：
 * {@code MD5(appSecret + 按参数名排序后 key+value 无分隔符拼接 + appSecret)}，UTF-8，大写十六进制。
 * {@code sign} 不参与拼接。存在 {@code encrypt_jd_param_json} 时先 AES 解密，再用解密后的明文
 * 作为 {@code jd_param_json} 参与签名；密文字段本身不参与。并行明文即使同时出现也忽略。</p>
 *
 * <p>不得复用美团、淘宝或富友验签。正确性只由合成测试密钥证明，真实京东平台验签为
 * {@code UNVERIFIED}。</p>
 */
public final class JdSignatureVerifier {

    public enum Outcome {
        VERIFIED,
        REJECTED,
        SIGNATURE_MISSING,
        NOT_CONFIGURED
    }

    private final String appSecret;
    private final String expectedAppKey;

    public JdSignatureVerifier(String appSecret, String expectedAppKey) {
        this.appSecret = appSecret == null ? "" : appSecret.trim();
        this.expectedAppKey = expectedAppKey == null ? "" : expectedAppKey.trim();
    }

    public boolean configured() {
        return !appSecret.isBlank();
    }

    public Verification verify(JdFormDecoder.DecodedForm form) {
        if (!configured()) {
            return new Verification(Outcome.NOT_CONFIGURED, null, false);
        }
        if (form == null) {
            return new Verification(Outcome.REJECTED, null, false);
        }
        String sign = form.text(JdFormDecoder.SIGN_PARAMETER);
        if (sign == null || sign.isBlank()) {
            return new Verification(Outcome.SIGNATURE_MISSING, null, false);
        }
        String appKey = form.text(JdFormDecoder.APP_KEY_PARAMETER);
        if (!expectedAppKey.isBlank() && (appKey == null || !expectedAppKey.equals(appKey))) {
            return new Verification(Outcome.REJECTED, null, false);
        }

        final String paramJson;
        final boolean encrypted;
        try {
            ResolvedParam resolved = resolveParamJson(form);
            paramJson = resolved.paramJson();
            encrypted = resolved.encrypted();
        } catch (JdProtocolException exception) {
            return new Verification(Outcome.REJECTED, null, false);
        }

        Map<String, String> forSign = new TreeMap<>();
        for (Map.Entry<String, String> entry : form.values().entrySet()) {
            if (JdFormDecoder.SIGN_PARAMETER.equals(entry.getKey())
                    || JdFormDecoder.ENCRYPT_PARAM_JSON.equals(entry.getKey())) {
                continue;
            }
            forSign.put(entry.getKey(), entry.getValue());
        }
        forSign.put(JdFormDecoder.PARAM_JSON, paramJson);

        String expected = signHex(forSign);
        Outcome outcome = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                sign.trim().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII))
                ? Outcome.VERIFIED : Outcome.REJECTED;
        return new Verification(outcome, paramJson, encrypted);
    }

    public String sign(Map<String, String> decodedParamsWithoutSign) {
        Map<String, String> sorted = new TreeMap<>(decodedParamsWithoutSign);
        sorted.remove(JdFormDecoder.SIGN_PARAMETER);
        sorted.remove(JdFormDecoder.ENCRYPT_PARAM_JSON);
        return signHex(sorted);
    }

    private String signHex(Map<String, String> sorted) {
        StringBuilder builder = new StringBuilder(appSecret);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            builder.append(entry.getKey()).append(entry.getValue() == null ? "" : entry.getValue());
        }
        builder.append(appSecret);
        return md5Upper(builder.toString());
    }

    private ResolvedParam resolveParamJson(JdFormDecoder.DecodedForm form) {
        boolean hasPlain = form.contains(JdFormDecoder.PARAM_JSON)
                && form.text(JdFormDecoder.PARAM_JSON) != null
                && !form.text(JdFormDecoder.PARAM_JSON).isBlank();
        boolean hasEncrypt = form.contains(JdFormDecoder.ENCRYPT_PARAM_JSON)
                && form.text(JdFormDecoder.ENCRYPT_PARAM_JSON) != null
                && !form.text(JdFormDecoder.ENCRYPT_PARAM_JSON).isBlank();
        // 旧系统以密文字段是否有内容判定加密路径；并行 jd_param_json 会被解密结果覆盖。
        if (hasEncrypt) {
            return new ResolvedParam(JdAesCipher.decrypt(appSecret, form.text(JdFormDecoder.ENCRYPT_PARAM_JSON)), true);
        }
        if (hasPlain) {
            return new ResolvedParam(form.text(JdFormDecoder.PARAM_JSON), false);
        }
        throw new JdProtocolException("JD_PARAM_JSON_MISSING");
    }

    private static String md5Upper(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("MD5 is unavailable", exception);
        }
    }

    public record Verification(Outcome outcome, String paramJson, boolean encrypted) {
    }

    private record ResolvedParam(String paramJson, boolean encrypted) {
    }
}
