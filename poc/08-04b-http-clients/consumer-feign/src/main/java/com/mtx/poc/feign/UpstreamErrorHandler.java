package com.mtx.poc.feign;

import java.net.SocketTimeoutException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import feign.FeignException;

@RestControllerAdvice
public class UpstreamErrorHandler {
    @ExceptionHandler(FeignException.class)
    public ResponseEntity<Map<String, Object>> handle(FeignException exception) {
        int status;
        if (exception.status() > 0) {
            status = exception.status();
        } else if (hasTimeoutCause(exception)) {
            status = 504;
        } else {
            status = 502;
        }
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
