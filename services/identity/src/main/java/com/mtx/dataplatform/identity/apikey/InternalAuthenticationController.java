package com.mtx.dataplatform.identity.apikey;

import com.mtx.dataplatform.contracts.auth.CallerAuthentication;
import com.mtx.dataplatform.contracts.auth.CallerAuthentication.AuthenticatedCaller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Optional;

/**
 * <pre>
 * 仅供 Gateway 使用的内部认证接口。
 * 用途：Gateway 把客户端提交的原始 API Key 转交 Identity 校验，换取可信 callerId。
 *
 * 设计取舍：凭证格式的解析（keyId 与 secret 的拆分）留在 Identity 一侧，
 * Gateway 只负责原样转发。这样凭证格式变化不影响 Gateway，也避免解析规则出现两份。
 *
 * 安全约束：
 * 1. 路径固定在 /internal/auth/verify，不经过业务 Gateway 路由（Gateway 只登记 /api/**）。
 * 2. 必须携带服务间令牌 X-Gateway-Token，且与 identity.internal-auth.gateway-token 一致；
 *    令牌未配置时接口直接拒绝，避免"未配置即放行"。
 * 3. 校验结果只有两种：200 + callerId，或 401 + 统一错误体；不返回凭证细节。
 * 4. 不记录明文 API Key 与服务间令牌。
 * </pre>
 */
@RestController
@RequestMapping(CallerAuthentication.INTERNAL_VERIFY_PATH)
public class InternalAuthenticationController {

    private static final Logger log = LoggerFactory.getLogger(InternalAuthenticationController.class);

    private final ApiKeyAuthenticationService authenticationService;
    private final String gatewayToken;

    public InternalAuthenticationController(
            ApiKeyAuthenticationService authenticationService,
            @Value("${identity.internal-auth.gateway-token:}") String gatewayToken
    ) {
        this.authenticationService = authenticationService;
        this.gatewayToken = gatewayToken == null ? "" : gatewayToken;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> verify(
            @RequestHeader(value = CallerAuthentication.GATEWAY_TOKEN_HEADER, required = false) String presentedToken,
            @RequestBody VerifyRequest request
    ) {
        // 服务间令牌必须先校验：未配置或为空时一律拒绝，不能退化成匿名接口。
        if (gatewayToken.isBlank() || !constantTimeEquals(gatewayToken, presentedToken)) {
            log.warn("Rejected internal auth call with missing or invalid gateway token");
            return unauthorized();
        }

        if (request == null || request.apiKey() == null || request.apiKey().isBlank()) {
            return unauthorized();
        }

        ApiKeyAuthenticationService.ParsedKey parsed = ApiKeyAuthenticationService.parse(request.apiKey());
        if (parsed == null) {
            // 格式不合法的凭证按认证失败处理，不透露期望格式。
            log.info("API key verification failed: malformed credential");
            return unauthorized();
        }

        Optional<AuthenticatedCaller> authenticated =
                authenticationService.authenticate(parsed.keyId(), parsed.secret());
        if (authenticated.isEmpty()) {
            // 只记录 keyId，绝不记录 secret。
            log.info("API key verification failed: keyId={}", parsed.keyId());
            return unauthorized();
        }

        AuthenticatedCaller caller = authenticated.get();
        log.info("API key verification succeeded: keyId={}, callerId={}", caller.keyId(), caller.callerId());
        return ResponseEntity.ok(caller);
    }

    private static ResponseEntity<Map<String, String>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("code", "UNAUTHORIZED", "message", "Authentication required"));
    }

    /** 恒定时间比较，避免令牌逐字节短路比较产生时序差异。 */
    private static boolean constantTimeEquals(String expected, String presented) {
        if (presented == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * 校验请求体：只有原始 API Key，不拆分为 keyId/secret。
     *
     * <p>该对象只在请求作用域内存在，不做持久化，也不出现在日志中。</p>
     */
    public record VerifyRequest(String apiKey) {
    }
}
