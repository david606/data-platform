package com.mtx.dataplatform.httpclient;

import com.mtx.dataplatform.common.CorrelationId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CorrelationIdClientHttpRequestInterceptorTest {

    private final CorrelationIdClientHttpRequestInterceptor interceptor =
            new CorrelationIdClientHttpRequestInterceptor();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void propagatesCurrentCorrelationId() throws Exception {
        MDC.put(CorrelationId.MDC_KEY, "corr-123");
        MockClientHttpRequest request =
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://identity-service/internal/ping"));

        interceptor.intercept(request, new byte[0], (outgoing, body) -> {
            assertEquals("corr-123", outgoing.getHeaders().getFirst(CorrelationId.HEADER_NAME));
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        });
    }

    @Test
    void doesNotInventCorrelationIdWhenNoRequestContextExists() throws Exception {
        MockClientHttpRequest request =
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://identity-service/internal/ping"));

        interceptor.intercept(request, new byte[0], (outgoing, body) -> {
            assertNull(outgoing.getHeaders().getFirst(CorrelationId.HEADER_NAME));
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        });
    }

    @Test
    void preservesCorrelationIdAlreadyProvidedByCaller() throws Exception {
        MDC.put(CorrelationId.MDC_KEY, "corr-from-mdc");
        MockClientHttpRequest request =
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://identity-service/internal/ping"));
        request.getHeaders().set(CorrelationId.HEADER_NAME, "corr-from-caller");

        interceptor.intercept(request, new byte[0], (outgoing, body) -> {
            assertEquals("corr-from-caller", outgoing.getHeaders().getFirst(CorrelationId.HEADER_NAME));
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
        });
    }
}
