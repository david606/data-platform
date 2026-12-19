package com.mtx.dataplatform.identity.apikey;

import com.mtx.dataplatform.contracts.auth.CallerAuthentication.AuthenticatedCaller;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * <pre>
 * API Key 校验服务。
 * 用途：把「凭证是否有效」的判定集中在一处，供内部认证接口复用。
 *
 * 1. 只接受 keyId + 明文 secret，返回可信 callerId；不做任何请求上下文解析。
 * 2. 明确区分三类结果，供上层映射为不同 HTTP 语义：
 *    - 凭证不存在或 secret 不匹配 → 认证失败（401）
 *    - 凭证存在但被禁用或已过期   → 认证失败（401），但日志可用不同 keyId 归因
 *    - 配置异常                   → 抛出异常，由上层作为服务错误处理
 * 3. 不记录明文 secret，只记录 keyId。
 * </pre>
 */
@Service
public class ApiKeyAuthenticationService {

    private final ApiKeyCredentialRepository repository;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public ApiKeyAuthenticationService(ApiKeyCredentialRepository repository) {
        this(repository, Clock.systemUTC());
    }

    ApiKeyAuthenticationService(ApiKeyCredentialRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * 校验一组凭证。
     *
     * @return 认证通过时的调用方身份；任何失败都返回 {@link Optional#empty()}，
     *         调用方不得据此放行，必须自行决定拒绝语义。
     */
    public Optional<AuthenticatedCaller> authenticate(String keyId, String presentedSecret) {
        Optional<ApiKeyCredential> candidate = repository.findByKeyId(keyId);
        if (candidate.isEmpty()) {
            // 不区分「keyId 不存在」与「secret 错误」，避免探测有效 keyId。
            return Optional.empty();
        }
        ApiKeyCredential credential = candidate.get();
        if (!credential.matches(presentedSecret)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (!credential.isUsableAt(now)) {
            // 凭证本身正确，但被禁用或已过期：仍然拒绝，且不返回 callerId。
            return Optional.empty();
        }
        return Optional.of(new AuthenticatedCaller(
                credential.callerId(),
                credential.keyId(),
                credential.expiresAt() == null ? null : credential.expiresAt().toString()
        ));
    }

    /**
     * 解析客户端提交的 API Key。
     *
     * <p>约定格式为 {@code <keyId>.<secret>}：keyId 用于定位凭证（可出现在日志中），
     * secret 是高熵随机串（不得记录）。格式解析集中在 Identity，Gateway 只做原样转发。</p>
     *
     * @return 解析结果；格式不合法时返回 {@code null}，由调用方按认证失败处理。
     */
    static ParsedKey parse(String apiKey) {
        if (apiKey == null) {
            return null;
        }
        int separator = apiKey.indexOf('.');
        // 必须恰好有一个分隔符，且两侧都非空。
        if (separator <= 0 || separator == apiKey.length() - 1) {
            return null;
        }
        String keyId = apiKey.substring(0, separator);
        String secret = apiKey.substring(separator + 1);
        if (secret.indexOf('.') >= 0) {
            return null;
        }
        return new ParsedKey(keyId, secret);
    }

    /** 解析后的凭证分量；{@code secret} 不得写入日志。 */
    record ParsedKey(String keyId, String secret) {
    }
}
