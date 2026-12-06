package com.mtx.dataplatform.httpclient;

import com.mtx.dataplatform.common.CorrelationId;
import org.slf4j.MDC;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Propagates the current request correlation identifier to downstream HTTP services.
 * W3C Trace Context propagation is provided separately by Micrometer Tracing instrumentation.
 */
public final class CorrelationIdClientHttpRequestInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(
            HttpRequest request,
            byte[] body,
            ClientHttpRequestExecution execution) throws IOException {
        String correlationId = MDC.get(CorrelationId.MDC_KEY);
        if (correlationId != null && !correlationId.isBlank()) {
            if (request.getHeaders().getFirst(CorrelationId.HEADER_NAME) == null) {
                request.getHeaders().set(CorrelationId.HEADER_NAME, correlationId);
            }
        }
        return execution.execute(request, body);
    }
}
