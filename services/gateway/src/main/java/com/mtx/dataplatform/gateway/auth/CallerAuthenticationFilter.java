package com.mtx.dataplatform.gateway.auth;

import com.mtx.dataplatform.contracts.auth.CallerAuthentication;
import com.mtx.dataplatform.contracts.auth.CallerAuthentication.AuthenticatedCaller;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <pre>
 * 业务 API 统一认证过滤器。
 * 用途：所有对外 /api/** 路由在进入 Gateway 路由转发前，必须先通过 Identity 校验。
 *
 * 处理顺序：
 * 1. 只拦截 /api/**；/internal/**、/actuator/** 与本过滤器无关（前者不被路由，后者是管理面）。
 * 2. 取出客户端提交的 X-Api-Key；缺失直接 401。
 * 3. 调用 Identity 内部认证接口换取可信 callerId；Identity 不可用时返回 503，绝不放行。
 * 4. 认证通过后，用包装请求「清除」客户端自带的 X-Caller-Id 与 X-Api-Key，
 *    并写入经过认证的 X-Caller-Id。
 * 5. 请求继续交给 Gateway 路由转发。
 *
 * 关键安全点：
 * - 不信任客户端提交的任何身份头；同名头在包装请求中被整体替换。
 * - API Key 与服务间令牌都不会出现在转发给下游的请求头里。
 * - 认证失败（401）与认证服务故障（503）严格区分，不混为一谈。
 * </pre>
 */
public class CallerAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CallerAuthenticationFilter.class);

    /** 业务 API 前缀：只有此前缀需要认证。 */
    private static final String BUSINESS_API_PREFIX = "/api/";

    private final CallerAuthenticationClient authenticationClient;
    private final ObjectMapper objectMapper;

    public CallerAuthenticationFilter(
            CallerAuthenticationClient authenticationClient,
            ObjectMapper objectMapper
    ) {
        this.authenticationClient = authenticationClient;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        // 只有 /api/** 需要认证。注意用 "/api/" 前缀，避免 /api 本身被误判。
        return path == null || !path.startsWith(BUSINESS_API_PREFIX);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String apiKey = request.getHeader(CallerAuthentication.API_KEY_HEADER);
        if (apiKey == null || apiKey.isBlank()) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
            return;
        }

        final AuthenticatedCaller caller;
        try {
            caller = authenticationClient.verify(apiKey);
        } catch (CallerAuthenticationClient.IdentityUnavailableException exception) {
            // 认证服务故障必须拒绝，不能因为无法判断而默认放行。
            log.warn("Identity unavailable while authenticating request: method={}, path={}",
                    request.getMethod(), request.getRequestURI());
            writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "AUTHENTICATION_UNAVAILABLE", "Authentication service is temporarily unavailable");
            return;
        } catch (CallerAuthenticationClient.InvalidCredentialException exception) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
            return;
        }

        // 用包装请求替换身份相关头，确保下游只能看到 Gateway 认证过的值。
        filterChain.doFilter(new AuthenticatedRequest(request, caller), response);
    }

    private void writeError(HttpServletResponse response, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getOutputStream(), Map.of("code", code, "message", message));
    }

    /**
     * 认证通过后的请求包装。
     *
     * <p>在读取请求头时：丢弃客户端的 {@code X-Api-Key}、{@code X-Caller-Id} 与
     * {@code X-Gateway-Token}，只暴露 Gateway 写入的可信 {@code X-Caller-Id}。
     * 这样即使下游直接读取头，也不可能拿到客户端伪造的身份或凭证。</p>
     */
    private static final class AuthenticatedRequest extends HttpServletRequestWrapper {

        /** 不允许转发给下游的请求头（大小写不敏感）。 */
        private static final Set<String> STRIPPED_HEADERS = Set.of(
                CallerAuthentication.API_KEY_HEADER.toLowerCase(java.util.Locale.ROOT),
                CallerAuthentication.CALLER_ID_HEADER.toLowerCase(java.util.Locale.ROOT),
                CallerAuthentication.GATEWAY_TOKEN_HEADER.toLowerCase(java.util.Locale.ROOT)
        );

        private final String callerId;

        private AuthenticatedRequest(HttpServletRequest request, AuthenticatedCaller caller) {
            super(request);
            this.callerId = caller.callerId();
        }

        @Override
        public String getHeader(String name) {
            if (CallerAuthentication.CALLER_ID_HEADER.equalsIgnoreCase(name)) {
                return callerId;
            }
            if (isStripped(name)) {
                return null;
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (CallerAuthentication.CALLER_ID_HEADER.equalsIgnoreCase(name)) {
                return Collections.enumeration(List.of(callerId));
            }
            if (isStripped(name)) {
                return Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>();
            Enumeration<String> original = super.getHeaderNames();
            while (original != null && original.hasMoreElements()) {
                String name = original.nextElement();
                if (!isStripped(name)) {
                    names.add(name);
                }
            }
            // 始终以单一可信值暴露 callerId。
            names.add(CallerAuthentication.CALLER_ID_HEADER);
            return Collections.enumeration(names);
        }

        /**
         * 供 Gateway 的过滤器链读取，避免依赖头名字符串比较。
         */
        Map<String, String> authenticatedHeaders() {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put(CallerAuthentication.CALLER_ID_HEADER, callerId);
            return Map.copyOf(headers);
        }

        private static boolean isStripped(String name) {
            return name != null
                    && STRIPPED_HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT));
        }
    }
}
