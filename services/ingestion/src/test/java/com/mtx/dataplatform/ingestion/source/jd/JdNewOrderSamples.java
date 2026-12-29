package com.mtx.dataplatform.ingestion.source.jd;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 合成京东 newOrder Form。使用测试密钥重算验签，证据等级 SYNTHETIC_TEST，
 * 不得描述为真实京东平台验签。
 */
final class JdNewOrderSamples {

    static final String SECRET = "0123456789abcdef0123456789abcdef";
    static final String APP_KEY = "jd-test-app-key";
    static final String BILL_ID = "JD20261229001";
    static final String STATUS = "32000";
    static final String TIMESTAMP = "2026-09-01 18:29:58";
    static final String PARAM_JSON =
            "{\"billId\":\"" + BILL_ID + "\",\"statusId\":\"" + STATUS + "\",\"timestamp\":\"" + TIMESTAMP + "\"}";
    static final String FORM = "application/x-www-form-urlencoded";

    private JdNewOrderSamples() {
    }

    static byte[] signedPlainForm() {
        return signedPlainForm(PARAM_JSON);
    }

    static byte[] signedPlainForm(String paramJson) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put(JdFormDecoder.APP_KEY_PARAMETER, APP_KEY);
        params.put(JdFormDecoder.PARAM_JSON, paramJson);
        String sign = new JdSignatureVerifier(SECRET, APP_KEY).sign(params);
        params.put(JdFormDecoder.SIGN_PARAMETER, sign);
        return encode(params);
    }

    static byte[] signedEncryptedForm() {
        String cipher = JdAesCipher.encrypt(SECRET, PARAM_JSON);
        Map<String, String> params = new LinkedHashMap<>();
        params.put(JdFormDecoder.APP_KEY_PARAMETER, APP_KEY);
        params.put(JdFormDecoder.ENCRYPT_PARAM_JSON, cipher);
        Map<String, String> forSign = new TreeMap<>();
        forSign.put(JdFormDecoder.APP_KEY_PARAMETER, APP_KEY);
        forSign.put(JdFormDecoder.PARAM_JSON, PARAM_JSON);
        String sign = new JdSignatureVerifier(SECRET, APP_KEY).sign(forSign);
        params.put(JdFormDecoder.SIGN_PARAMETER, sign);
        return encode(params);
    }

    static byte[] tamperedSignForm() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put(JdFormDecoder.APP_KEY_PARAMETER, APP_KEY);
        params.put(JdFormDecoder.PARAM_JSON, PARAM_JSON);
        params.put(JdFormDecoder.SIGN_PARAMETER, "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF");
        return encode(params);
    }

    private static byte[] encode(Map<String, String> params) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!builder.isEmpty()) {
                builder.append('&');
            }
            builder.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }
}
