package com.mtx.dataplatform.it.provider;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class ProviderController {

    @GetMapping("/internal/probe")
    public Map<String, String> probe(
            @RequestHeader(name = "X-Correlation-Id", required = false) String correlationId) {
        return Map.of(
                "service", "http-client-test-provider",
                "instance", System.getenv().getOrDefault("HOSTNAME", "unknown"),
                "correlationId", correlationId == null ? "" : correlationId);
    }
}
