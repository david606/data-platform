package com.mtx.dataplatform.observability;

import com.mtx.dataplatform.common.CorrelationId;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

public final /**
 * <pre>
 * HTTP 请求关联 ID 过滤器
 * 用途：为每个 Web 请求建立统一 Correlation ID，并写入响应 Header 和日志 MDC。
 * 1. 优先使用经过白名单校验的请求 Header；非法或缺失时生成新的 UUID。
 * 2. 请求结束后无论成功或异常都清理 MDC，避免线程复用造成上下文串扰。
 * 3. 过滤器只负责技术链路追踪，不承载用户身份或业务权限信息。
 * </pre>
 */
class CorrelationIdFilter extends OncePerRequestFilter {
    public static final String HEADER_NAME = "X-Correlation-Id";
    private static final String MDC_KEY = "correlationId";

    @Override
    /**
     * <pre>
     * 处理单次 HTTP 请求的关联 ID 上下文
     * 用途：将关联 ID 贯穿当前请求处理链，并确保线程日志上下文在结束时清理。
     * </pre>
     */
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        CorrelationId correlationId = CorrelationId.fromUntrusted(request.getHeader(HEADER_NAME));
        response.setHeader(HEADER_NAME, correlationId.value());
        MDC.put(MDC_KEY, correlationId.value());

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
