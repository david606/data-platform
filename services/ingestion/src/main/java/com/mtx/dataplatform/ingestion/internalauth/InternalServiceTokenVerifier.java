package com.mtx.dataplatform.ingestion.internalauth;

import com.mtx.dataplatform.contracts.auth.InternalServiceAuthentication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * <pre>
 * Worker → Ingestion 内部服务令牌校验。
 *
 * 1. 令牌只从配置读取（环境变量 WORKER_INGESTION_TOKEN 注入），不写入代码。
 * 2. 未配置（null / 空白）时一律拒绝，不退化为匿名接口。
 * 3. 使用 {@link MessageDigest#isEqual} 恒定时间比较，避免逐字节短路产生时序差异。
 * 4. 令牌值不得出现在日志、异常或响应中：本类只输出结论码。
 * 5. 不复用 IDENTITY_GATEWAY_TOKEN：两者语义与暴露面不同，混用会扩大泄露范围。
 * </pre>
 */
@Component
public class InternalServiceTokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(InternalServiceTokenVerifier.class);

    private final String configuredToken;

    public InternalServiceTokenVerifier(
            @Value("${ingestion.internal-auth.worker-token:}") String configuredToken) {
        this.configuredToken = configuredToken == null ? "" : configuredToken;
        if (this.configuredToken.isBlank()) {
            // 启动不失败：九个服务必须能独立启动，令牌缺失只在受保护请求上表现为拒绝。
            log.warn("ingestion.internal-auth.worker-token 未配置：原始报文读取接口将拒绝所有请求（INTERNAL_AUTH_NOT_CONFIGURED）。"
                    + "如需 Worker 读取原始报文，请通过环境变量 WORKER_INGESTION_TOKEN 注入同一令牌。");
        }
    }

    /** 是否已配置令牌。未配置时调用方必须返回 503 而不是 401。 */
    public boolean configured() {
        return !configuredToken.isBlank();
    }

    /**
     * 校验提交的服务令牌。
     *
     * @return 校验结论；调用方必须据此决定响应，不得因返回 false 而放行
     */
    public Verdict verify(String presentedToken) {
        if (!configured()) {
            return Verdict.NOT_CONFIGURED;
        }
        if (presentedToken == null || presentedToken.isBlank()) {
            return Verdict.MISSING;
        }
        return constantTimeEquals(configuredToken, presentedToken) ? Verdict.VERIFIED : Verdict.REJECTED;
    }

    /**
     * 服务标识是否被授权读取原始报文。
     *
     * <p>当前只授权 {@link InternalServiceAuthentication#WORKER_RUNTIME_SERVICE_ID}。
     * 不建设通用权限中心：这是一个显式的、可审查的允许列表。</p>
     */
    public boolean mayReadRawPayload(String serviceId) {
        return InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID.equals(serviceId);
    }

    /** 恒定时间比较，避免令牌逐字节短路比较产生时序差异。 */
    private static boolean constantTimeEquals(String expected, String presented) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    /** 校验结论。只用于服务端决策与审计，不返回给调用方。 */
    public enum Verdict {
        /** 服务端未配置令牌，无法认证任何调用方。 */
        NOT_CONFIGURED,
        /** 调用方未提交令牌。 */
        MISSING,
        /** 令牌存在但值不匹配。 */
        REJECTED,
        /** 令牌有效。 */
        VERIFIED
    }
}
