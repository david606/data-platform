package com.mtx.dataplatform.ingestion.source.fuiou;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 富友支付推送验签配置。与订单推送密钥相互独立。
 *
 * <p>{@code merchantSecrets} 按 {@code mchntCd} 选择密钥；未命中时使用 {@code callbackSecret}。</p>
 */
@ConfigurationProperties(prefix = "ingestion.fuiou.payment")
public class FuiouPaymentProperties {

    private String callbackSecret = "";
    private String requestUrl = "";
    private boolean requireSignature = true;
    private Map<String, String> merchantSecrets = new LinkedHashMap<>();

    public String getCallbackSecret() {
        return callbackSecret;
    }

    public void setCallbackSecret(String callbackSecret) {
        this.callbackSecret = callbackSecret == null ? "" : callbackSecret;
    }

    public String getRequestUrl() {
        return requestUrl;
    }

    public void setRequestUrl(String requestUrl) {
        this.requestUrl = requestUrl == null ? "" : requestUrl;
    }

    public boolean isRequireSignature() {
        return requireSignature;
    }

    public void setRequireSignature(boolean requireSignature) {
        this.requireSignature = requireSignature;
    }

    public Map<String, String> getMerchantSecrets() {
        return merchantSecrets;
    }

    public void setMerchantSecrets(Map<String, String> merchantSecrets) {
        this.merchantSecrets = merchantSecrets == null ? new LinkedHashMap<>() : merchantSecrets;
    }

    public String secretFor(String mchntCd) {
        if (mchntCd != null && merchantSecrets.containsKey(mchntCd)) {
            String merchantSecret = merchantSecrets.get(mchntCd);
            if (merchantSecret != null && !merchantSecret.isBlank()) {
                return merchantSecret.trim();
            }
        }
        return callbackSecret == null ? "" : callbackSecret.trim();
    }
}
