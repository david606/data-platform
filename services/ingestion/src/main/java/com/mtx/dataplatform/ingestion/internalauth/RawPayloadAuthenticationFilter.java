package com.mtx.dataplatform.ingestion.internalauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.auth.InternalServiceAuthentication;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * <pre>
 * 原始报文读取接口的服务身份认证与授权。
 *
 * 作用范围：仅 {@code GET /internal/ingestion/records/{id}/raw-payload}。
 * 其他内部接口（事件接入、美团回调）不受本过滤器影响——它们的信任边界不同。
 *
 * 处理顺序：
 * 1. 服务端未配置令牌 → 503 AUTHENTICATION_UNAVAILABLE（不放行，也不谎称 401）。
 * 2. 缺少或空白 X-Service-Token → 401。
 * 3. 令牌不匹配（恒定时间比较）→ 401。
 * 4. 令牌有效但服务标识未被授权读取 → 404（不区分「无权限」与「不存在」，防资源枚举）。
 * 5. 通过 → 继续；资源是否存在由 Controller 判定并记录审计。
 *
 * 关键安全点：
 * - 不信任 X-Service-Id 单独作为身份：它只在与有效令牌同时出现时才参与授权判定。
 * - 令牌不写入日志、异常或响应体。
 * - 所有分支都产生审计记录，失败不静默。
 * </pre>
 */
public class RawPayloadAuthenticationFilter extends OncePerRequestFilter {

    /** 受保护路径的固定后缀；用正则避免把相似路径误纳入保护范围。 */
    static final String PROTECTED_PATH_PATTERN =
            "^/internal/ingestion/records/[^/]+/raw-payload$";

    private static final String SERVICE_ID_HEADER = "X-Service-Id";

    private final InternalServiceTokenVerifier tokenVerifier;
    private final InternalAccessAuditor auditor;
    private final ObjectMapper objectMapper;

    public RawPayloadAuthenticationFilter(
            InternalServiceTokenVerifier tokenVerifier,
            InternalAccessAuditor auditor,
            ObjectMapper objectMapper) {
        this.tokenVerifier = tokenVerifier;
        this.auditor = auditor;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        // 只按路径决定是否认证，不按 HTTP 方法放行。
        //
        // 修复背景（E2-01-SEC-03）：此前对非 GET 方法直接返回 true，导致 HEAD 跳过认证。
        // Spring MVC 会把 HEAD 分派到 @GetMapping 处理方法，因此未认证的 HEAD 会真实读取原始报文
        // 并返回 X-Payload-SHA256（实测：无令牌 HEAD → 200）。任何非 GET 方法都必须先过认证，
        // 由本类统一拒绝，而不是交给下游按方法语义处理。
        return path == null || !path.matches(PROTECTED_PATH_PATTERN);
    }

    /**
     * 本接口只支持 GET。
     *
     * <p>HEAD 不为兼容而支持：它不返回响应体，但会暴露资源存在性与内容摘要，
     * 且需要额外的授权判定路径。直接拒绝比「支持但不返回体」更小的攻击面。</p>
     */
    private static final String SUPPORTED_METHOD = "GET";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String recordId = extractRecordId(path);
        String serviceId = request.getHeader(SERVICE_ID_HEADER);
        String presentedToken = request.getHeader(InternalServiceAuthentication.SERVICE_TOKEN_HEADER);

        // 方法检查先于认证：不支持的方法在任何情况下都不得读取原始报文。
        // 放在认证之前是有意的——未认证的 HEAD/POST 不应获得「认证失败」这一信息，
        // 也不应因方法不同而走进不同的授权分支。
        if (!SUPPORTED_METHOD.equalsIgnoreCase(request.getMethod())) {
            auditor.rawPayloadAccess(serviceId, recordId, InternalAccessAuditor.Outcome.DENIED,
                    InternalAccessAuditor.Reason.METHOD_NOT_ALLOWED, request.getMethod(), path);
            writeError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED,
                    "METHOD_NOT_ALLOWED", "Only GET is supported for this endpoint");
            return;
        }

        InternalServiceTokenVerifier.Verdict verdict = tokenVerifier.verify(presentedToken);

        if (verdict == InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED) {
            auditor.rawPayloadAccess(serviceId, recordId, InternalAccessAuditor.Outcome.DENIED,
                    InternalAccessAuditor.Reason.AUTH_NOT_CONFIGURED, request.getMethod(), path);
            writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "AUTHENTICATION_UNAVAILABLE", "Authentication service is temporarily unavailable");
            return;
        }

        if (verdict == InternalServiceTokenVerifier.Verdict.MISSING) {
            auditor.rawPayloadAccess(serviceId, recordId, InternalAccessAuditor.Outcome.DENIED,
                    InternalAccessAuditor.Reason.TOKEN_MISSING, request.getMethod(), path);
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "UNAUTHORIZED", "Authentication required");
            return;
        }

        if (verdict == InternalServiceTokenVerifier.Verdict.REJECTED) {
            auditor.rawPayloadAccess(serviceId, recordId, InternalAccessAuditor.Outcome.DENIED,
                    InternalAccessAuditor.Reason.TOKEN_INVALID, request.getMethod(), path);
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "UNAUTHORIZED", "Authentication required");
            return;
        }

        // 令牌有效。服务标识仍必须被授权：仅有有效令牌不足以读取原始报文。
        if (!tokenVerifier.mayReadRawPayload(serviceId)) {
            auditor.rawPayloadAccess(serviceId, recordId, InternalAccessAuditor.Outcome.DENIED,
                    InternalAccessAuditor.Reason.SERVICE_NOT_PERMITTED, request.getMethod(), path);
            // 返回 404 而不是 403：避免向已认证但未授权的调用方确认资源存在。
            writeError(response, HttpServletResponse.SC_NOT_FOUND, "NOT_FOUND", "Resource not found");
            return;
        }

        filterChain.doFilter(request, response);
    }

    /** 从受保护路径中取出资源标识，仅用于审计。 */
    private static String extractRecordId(String path) {
        String prefix = "/internal/ingestion/records/";
        if (path == null || !path.startsWith(prefix)) {
            return null;
        }
        String remainder = path.substring(prefix.length());
        int slash = remainder.indexOf('/');
        return slash < 0 ? remainder : remainder.substring(0, slash);
    }

    private void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getOutputStream(), Map.of("code", code, "message", message));
    }
}
