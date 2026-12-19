package com.mtx.dataplatform.contracts.auth;

/**
 * <pre>
 * 业务 API 认证的共享契约。
 * 用途：统一 Gateway 与 Identity 之间的头名称、调用方身份结构，避免两端各写一套字面量。
 *
 * 1. 只定义稳定的传输契约，不包含任何凭证内容或校验逻辑。
 * 2. {@code X-Api-Key} 只用于 Gateway 入站；转发给下游前必须移除。
 * 3. {@code X-Caller-Id} 由 Gateway 在认证通过后写入；客户端提交的同名头必须先清除。
 * 4. {@code X-Gateway-Token} 只用于 Gateway 调用 Identity 的内部认证接口，不得转发下游。
 * </pre>
 */
public final class CallerAuthentication {

    /** 客户端提交凭证使用的请求头。 */
    public static final String API_KEY_HEADER = "X-Api-Key";

    /** 认证通过后由 Gateway 写入的可信调用方标识。 */
    public static final String CALLER_ID_HEADER = "X-Caller-Id";

    /** Gateway 调用 Identity 内部认证接口时使用的服务间令牌头。 */
    public static final String GATEWAY_TOKEN_HEADER = "X-Gateway-Token";

    /** 内部认证接口路径；不经由业务 Gateway 对外暴露。 */
    public static final String INTERNAL_VERIFY_PATH = "/internal/auth/verify";

    private CallerAuthentication() {
    }

    /**
     * 认证通过后的调用方身份。
     *
     * <p>{@code expiresAt} 使用 ISO-8601 字符串而不是时间类型，避免 Gateway 与 Identity
     * 的 ObjectMapper 配置差异导致反序列化失败。</p>
     */
    public record AuthenticatedCaller(String callerId, String keyId, String expiresAt) {
        public AuthenticatedCaller {
            if (callerId == null || callerId.isBlank()) {
                throw new IllegalArgumentException("callerId must not be blank");
            }
            if (keyId == null || keyId.isBlank()) {
                throw new IllegalArgumentException("keyId must not be blank");
            }
        }
    }
}
