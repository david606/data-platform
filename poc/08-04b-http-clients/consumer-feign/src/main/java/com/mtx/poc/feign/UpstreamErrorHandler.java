package com.mtx.poc.feign;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import feign.FeignException;

@RestControllerAdvice
public class UpstreamErrorHandler {
    @ExceptionHandler(FeignException.class)
    public ResponseEntity<Map<String, Object>> handle(FeignException exception) {
        int status = exception.status() > 0 ? exception.status() : 502;
        return ResponseEntity.status(status).body(Map.of("upstreamStatus", status));
    }
}
