package com.mtx.poc.httpclient;

import java.net.SocketTimeoutException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@RestControllerAdvice
public class UpstreamErrorHandler {
    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<Map<String, Object>> handleResponse(RestClientResponseException exception) {
        int status = exception.getStatusCode().value();
        return ResponseEntity.status(status).body(Map.of("upstreamStatus", status));
    }

    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<Map<String, Object>> handleTransport(ResourceAccessException exception) {
        int status = hasTimeoutCause(exception) ? 504 : 502;
        return ResponseEntity.status(status).body(Map.of("upstreamStatus", status));
    }

    private boolean hasTimeoutCause(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}
