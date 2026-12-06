package com.mtx.poc.httpclient;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientResponseException;

@RestControllerAdvice
public class UpstreamErrorHandler {
    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<Map<String, Object>> handle(RestClientResponseException exception) {
        return ResponseEntity.status(exception.getStatusCode())
                .body(Map.of("upstreamStatus", exception.getStatusCode().value()));
    }
}
