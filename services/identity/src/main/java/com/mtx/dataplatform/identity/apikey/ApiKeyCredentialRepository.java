package com.mtx.dataplatform.identity.apikey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * <pre>
 * 从外部配置加载的 API Key 凭证仓库。
 * 用途：在不引入数据库的前提下提供可轮换、可禁用、可过期的凭证来源。
 *
 * 1. 凭证只来自 {@code identity.api-keys} 配置（环境变量或受保护的配置文件），
 *    不硬编码在 Java 源码中，也不提交真实密钥到 Git。
 * 2. 存储的是 SHA-256 哈希而非明文；明文仅由平台在发放时保存。
 * 3. 支持轮换：同一 callerId 可以同时存在新旧两个 keyId，旧凭证在过期或禁用后自然失效。
 * 4. 启动时校验配置：哈希格式错误、keyId 重复都会立即失败，避免带病运行。
 * </pre>
 */
@Component
@ConfigurationProperties(prefix = "identity")
public class ApiKeyCredentialRepository {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyCredentialRepository.class);

    /** 配置项：keyId → 凭证定义。 */
    private List<KeyDefinition> apiKeys = new ArrayList<>();

    private volatile Map<String, ApiKeyCredential> credentialsByKeyId = Map.of();

    public List<KeyDefinition> getApiKeys() {
        return apiKeys;
    }

    public void setApiKeys(List<KeyDefinition> apiKeys) {
        this.apiKeys = apiKeys == null ? new ArrayList<>() : new ArrayList<>(apiKeys);
    }

    /**
     * 在容器启动后构建索引。使用 {@code @jakarta.annotation.PostConstruct} 语义：
     * 由 {@link ApiKeyCredentialRepositoryInitializer} 在属性绑定完成后调用。
     */
    void rebuild() {
        Map<String, ApiKeyCredential> indexed = new LinkedHashMap<>();
        for (KeyDefinition definition : apiKeys) {
            ApiKeyCredential credential = definition.toCredential();
            if (indexed.putIfAbsent(credential.keyId(), credential) != null) {
                throw new IllegalStateException("Duplicate API key id in configuration: " + credential.keyId());
            }
        }
        this.credentialsByKeyId = Map.copyOf(indexed);
        // 只记录 keyId 与启用状态，不记录哈希或明文。
        log.info("Loaded {} API key credential(s): {}", indexed.size(),
                indexed.values().stream().map(ApiKeyCredential::keyId).toList());
    }

    /** 按 keyId 精确查找；不做任何模糊匹配或回退。 */
    public Optional<ApiKeyCredential> findByKeyId(String keyId) {
        if (keyId == null || keyId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(credentialsByKeyId.get(keyId));
    }

    /** 当前已加载的凭证数量，供健康检查与测试断言使用。 */
    public int size() {
        return credentialsByKeyId.size();
    }

    /**
     * 配置中的单条凭证定义。
     *
     * <p>{@code secretHash} 必须是明文 API Key 的 SHA-256 小写十六进制。</p>
     */
    public static class KeyDefinition {

        private String keyId;
        private String callerId;
        private String secretHash;
        private boolean enabled = true;
        private String expiresAt;

        public String getKeyId() {
            return keyId;
        }

        public void setKeyId(String keyId) {
            this.keyId = keyId;
        }

        public String getCallerId() {
            return callerId;
        }

        public void setCallerId(String callerId) {
            this.callerId = callerId;
        }

        public String getSecretHash() {
            return secretHash;
        }

        public void setSecretHash(String secretHash) {
            this.secretHash = secretHash;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getExpiresAt() {
            return expiresAt;
        }

        public void setExpiresAt(String expiresAt) {
            this.expiresAt = expiresAt;
        }

        ApiKeyCredential toCredential() {
            Instant expiry = null;
            if (expiresAt != null && !expiresAt.isBlank()) {
                try {
                    expiry = Instant.parse(expiresAt);
                } catch (RuntimeException exception) {
                    // 不把原始值写进异常消息，避免泄露配置细节。
                    throw new IllegalStateException(
                            "API key expiresAt must be ISO-8601 instant for keyId=" + keyId, exception);
                }
            }
            return new ApiKeyCredential(
                    keyId,
                    callerId,
                    ApiKeyCredential.parseSecretHash(secretHash),
                    enabled,
                    expiry
            );
        }
    }
}
