package com.mtx.dataplatform.ingestion.source.meituan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验签实现的<b>合成密钥</b>测试。
 *
 * <p><b>证据等级：{@code SYNTHETIC_TEST}。</b>本类使用硬编码的合成密钥
 * {@code synthetic-secret-not-from-meituan}，只能证明「实现与官方算法条文自洽」，
 * <b>不能</b>证明「与美团平台一致」。</p>
 *
 * <p><b>真实平台验签为 {@code UNVERIFIED}</b>：仓库内没有合法真实测试密钥
 * （{@code NOT_AVAILABLE}），10 份订单族样本的 {@code sig} 均为 {@code REDACTED}。
 * 本类任何断言都不得被引用为「美团验签已通过」的证据。</p>
 */
class MeituanSignatureVerifierSyntheticTest {

    /** 合成密钥。不是美团密钥，不得用于任何真实联调。 */
    private static final String SYNTHETIC_SECRET = "synthetic-secret-not-from-meituan";
    private static final String SYNTHETIC_URL = "https://callback.example.test/internal/ingestion/meituan/callbacks/order-status";

    private final MeituanSignatureVerifier verifier = new MeituanSignatureVerifier(SYNTHETIC_SECRET);

    /** 按官方条文独立复算，避免「用被测实现验证被测实现」。 */
    private static String expectedSignature(String url, String sortedJoined, String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest((url + "?" + sortedJoined + secret).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static MeituanFormDecoder.DecodedForm form(String body) {
        return MeituanFormDecoder.decode(body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 合成密钥下签名正确的报文通过验签")
    void correctSyntheticSignatureIsVerified() {
        String body = "order_id=9000000000000000001&app_id=10001&timestamp=1796539415";
        // 按参数名字母序：app_id, order_id, timestamp
        String joined = "app_id=10001&order_id=9000000000000000001&timestamp=1796539415";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        var withSig = form(body + "&sig=" + sig);
        assertThat(verifier.verify(SYNTHETIC_URL, withSig))
                .isEqualTo(MeituanSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 篡改 sig 后验签失败")
    void tamperedSignatureIsRejected() {
        String body = "order_id=9000000000000000001&app_id=10001&timestamp=1796539415";
        String joined = "app_id=10001&order_id=9000000000000000001&timestamp=1796539415";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);
        // 翻转最后一个字符，保持长度一致（避免因长度不同而走短路比较）。
        char last = sig.charAt(sig.length() - 1);
        String tampered = sig.substring(0, sig.length() - 1) + (last == '0' ? '1' : '0');

        assertThat(verifier.verify(SYNTHETIC_URL, form(body + "&sig=" + tampered)))
                .isEqualTo(MeituanSignatureVerifier.Outcome.REJECTED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 sig 与 sig 错误是两种不同结论")
    void missingSignatureIsDistinctFromRejected() {
        assertThat(verifier.verify(SYNTHETIC_URL, form("order_id=1&app_id=2")))
                .isEqualTo(MeituanSignatureVerifier.Outcome.SIGNATURE_MISSING);
        assertThat(verifier.verify(SYNTHETIC_URL, form("order_id=1&app_id=2&sig=")))
                .isEqualTo(MeituanSignatureVerifier.Outcome.SIGNATURE_MISSING);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 未配置密钥返回 NOT_CONFIGURED，不伪装成通过")
    void unconfiguredSecretIsNotVerified() {
        MeituanSignatureVerifier noSecret = new MeituanSignatureVerifier("");
        assertThat(noSecret.configured()).isFalse();
        assertThat(noSecret.verify(SYNTHETIC_URL, form("order_id=1&sig=abc")))
                .isEqualTo(MeituanSignatureVerifier.Outcome.NOT_CONFIGURED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 空值参数以 key= 形式参与拼接")
    void emptyValuedParameterParticipates() {
        String body = "app_id=10001&cancel_reason=&order_id=1";
        // 空值必须产生 "cancel_reason=" 而不是被跳过。
        String joined = "app_id=10001&cancel_reason=&order_id=1";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        assertThat(verifier.verify(SYNTHETIC_URL, form(body + "&sig=" + sig)))
                .isEqualTo(MeituanSignatureVerifier.Outcome.VERIFIED);

        // 反证：若实现跳过空值，正确签名应当是下面这个，且上面的断言会失败。
        String withoutEmpty = expectedSignature(SYNTHETIC_URL, "app_id=10001&order_id=1", SYNTHETIC_SECRET);
        assertThat(sig).isNotEqualTo(withoutEmpty);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 签名参数本身不参与拼接")
    void signatureParameterIsExcluded() {
        String joined = "app_id=10001&order_id=1";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        // 若 sig 被误纳入拼接，结果会不同，验签将失败。
        assertThat(verifier.verify(SYNTHETIC_URL, form("app_id=10001&order_id=1&sig=" + sig)))
                .isEqualTo(MeituanSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 参数按名字母序拼接，与请求体顺序无关")
    void parameterOrderFollowsAlphabeticalSort() {
        String joined = "app_id=10001&order_id=1&timestamp=99";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        // 请求体顺序与排序后顺序不同，仍应通过。
        assertThat(verifier.verify(SYNTHETIC_URL, form("timestamp=99&order_id=1&app_id=10001&sig=" + sig)))
                .isEqualTo(MeituanSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 两次解码后的值参与拼接（中文与百分号编码）")
    void twiceDecodedValuesParticipate() {
        // 原始值 %25E5%25B0%2591... 解两次后为「少送错送」。
        String body = "app_id=10001&reason=%25E5%25B0%2591%25E9%2580%2581%25E9%2594%2599%25E9%2580%2581";
        String joined = "app_id=10001&reason=少送错送";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        assertThat(verifier.verify(SYNTHETIC_URL, form(body + "&sig=" + sig)))
                .isEqualTo(MeituanSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: sig 大小写不影响结论（实现按小写十六进制比对）")
    void uppercaseSignatureIsNormalized() {
        String joined = "app_id=10001&order_id=1";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        assertThat(verifier.verify(SYNTHETIC_URL, form("app_id=10001&order_id=1&sig=" + sig.toUpperCase())))
                .isEqualTo(MeituanSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 不同 URL 产生不同签名（URL 参与拼接）")
    void requestUrlParticipatesInSignature() {
        String joined = "app_id=10001&order_id=1";
        String sig = expectedSignature(SYNTHETIC_URL, joined, SYNTHETIC_SECRET);

        assertThat(verifier.verify("https://other.example.test/callback", form("app_id=10001&order_id=1&sig=" + sig)))
                .isEqualTo(MeituanSignatureVerifier.Outcome.REJECTED);
    }
}
