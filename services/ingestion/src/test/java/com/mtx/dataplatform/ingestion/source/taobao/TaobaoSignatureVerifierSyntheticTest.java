package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 淘宝闪购验签实现的<b>合成密钥</b>测试。
 *
 * <p><b>证据等级：{@code SYNTHETIC_TEST}。</b>本类使用硬编码的合成密钥
 * {@code synthetic-secret-not-from-taobao}，只能证明「实现与旧系统
 * {@code verifyByType12} 条文自洽」，<b>不能</b>证明「与淘宝平台一致」。</p>
 *
 * <p><b>真实平台验签为 {@code UNVERIFIED}</b>：仓库内没有合法真实测试密钥，
 * 也没有脱敏 217 JSON 样本。本类任何断言都不得被引用为「淘宝验签已通过」的证据。</p>
 */
class TaobaoSignatureVerifierSyntheticTest {

    private static final String SYNTHETIC_SECRET = "synthetic-secret-not-from-taobao";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TaobaoSignatureVerifier verifier = new TaobaoSignatureVerifier(SYNTHETIC_SECRET, JSON);

    /**
     * 按旧系统 {@code verifyByType12} 独立复算，避免「用被测实现验证被测实现」。
     */
    static String expectedSignature(String unsignedJson, String secret) {
        try {
            var root = JSON.readTree(unsignedJson);
            TreeMap<String, String> sorted = new TreeMap<>();
            root.fields().forEachRemaining(entry -> {
                var value = entry.getValue();
                if (!"signature".equals(entry.getKey()) && value != null && !value.isNull()) {
                    sorted.put(entry.getKey(),
                            value.isValueNode() ? value.asText() : value.toString());
                }
            });
            StringBuilder content = new StringBuilder();
            sorted.forEach((key, value) -> content.append(key).append("=").append(value));
            content.append(secret);
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(content.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    static byte[] signedBody(String unsignedJson, String secret) {
        String signature = expectedSignature(unsignedJson, secret);
        String signed = unsignedJson.substring(0, unsignedJson.length() - 1)
                + ",\"signature\":\"" + signature + "\"}";
        return signed.getBytes(StandardCharsets.UTF_8);
    }

    private static String unsigned217() {
        return "{\"type\":217,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\"}";
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 合成密钥下签名正确的报文通过验签")
    void correctSyntheticSignatureIsVerified() {
        byte[] body = signedBody(unsigned217(), SYNTHETIC_SECRET);
        String signature = expectedSignature(unsigned217(), SYNTHETIC_SECRET);

        assertThat(signature).isEqualTo(signature.toUpperCase(Locale.ROOT));
        assertThat(verifier.verify(body, signature))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 篡改 signature 后验签失败")
    void tamperedSignatureIsRejected() {
        String signature = expectedSignature(unsigned217(), SYNTHETIC_SECRET);
        char last = signature.charAt(signature.length() - 1);
        String tampered = signature.substring(0, signature.length() - 1) + (last == '0' ? '1' : '0');
        byte[] body = (unsigned217().substring(0, unsigned217().length() - 1)
                + ",\"signature\":\"" + tampered + "\"}").getBytes(StandardCharsets.UTF_8);

        assertThat(verifier.verify(body, tampered))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.REJECTED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 signature 与 signature 错误是两种不同结论")
    void missingSignatureIsDistinctFromRejected() {
        byte[] body = unsigned217().getBytes(StandardCharsets.UTF_8);
        assertThat(verifier.verify(body, null))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.SIGNATURE_MISSING);
        assertThat(verifier.verify(body, "  "))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.SIGNATURE_MISSING);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 未配置密钥返回 NOT_CONFIGURED，不伪装成通过")
    void unconfiguredSecretIsNotVerified() {
        TaobaoSignatureVerifier noSecret = new TaobaoSignatureVerifier("", JSON);
        assertThat(noSecret.configured()).isFalse();
        assertThat(noSecret.verify(unsigned217().getBytes(StandardCharsets.UTF_8), "ABC"))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.NOT_CONFIGURED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: signature 字段本身不参与拼接")
    void signatureFieldIsExcluded() {
        byte[] body = signedBody(unsigned217(), SYNTHETIC_SECRET);
        String signature = expectedSignature(unsigned217(), SYNTHETIC_SECRET);
        assertThat(verifier.verify(body, signature))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.VERIFIED);
        assertThat(verifier.sign(body)).isEqualTo(signature);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 字段按名字典序拼接，与 JSON 书写顺序无关")
    void parameterOrderFollowsAlphabeticalSort() {
        String reordered = "{\"requestId\":\"third-217\",\"timestamp\":1000,\"appId\":\"10001\","
                + "\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\",\"type\":217}";
        String signature = expectedSignature(unsigned217(), SYNTHETIC_SECRET);
        byte[] body = signedBody(reordered, SYNTHETIC_SECRET);

        assertThat(expectedSignature(reordered, SYNTHETIC_SECRET)).isEqualTo(signature);
        assertThat(verifier.verify(body, signature))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 签名大小写不影响结论（实现忽略大小写比较）")
    void lowercaseSignatureIsAccepted() {
        String signature = expectedSignature(unsigned217(), SYNTHETIC_SECRET);
        byte[] body = signedBody(unsigned217(), SYNTHETIC_SECRET);

        assertThat(verifier.verify(body, signature.toLowerCase(Locale.ROOT)))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 空值字段跳过，不参与拼接")
    void nullFieldIsSkipped() {
        String withNull = "{\"type\":217,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\",\"extra\":null}";
        String signature = expectedSignature(unsigned217(), SYNTHETIC_SECRET);
        byte[] body = signedBody(withNull, SYNTHETIC_SECRET);

        assertThat(expectedSignature(withNull, SYNTHETIC_SECRET)).isEqualTo(signature);
        assertThat(verifier.verify(body, signature))
                .isEqualTo(TaobaoSignatureVerifier.Outcome.VERIFIED);
    }
}
