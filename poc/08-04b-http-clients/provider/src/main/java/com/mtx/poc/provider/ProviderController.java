package com.mtx.poc.provider;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ProviderController {
    @GetMapping("/ping")
    public Map<String, String> ping(@RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        return Map.of("instance", System.getenv().getOrDefault("HOSTNAME", "unknown"),
                "service", "poc-provider", "traceId", traceId == null ? "" : traceId);
    }

    @PostMapping("/echo")
    public Map<String, Object> echo(@RequestBody Map<String, Object> body) {
        return Map.of("instance", System.getenv().getOrDefault("HOSTNAME", "unknown"), "body", body);
    }

    @GetMapping("/fail")
    public Map<String, String> fail() {
        throw new IllegalStateException("intentional-poc-500");
    }

    @GetMapping("/slow")
    public Map<String, String> slow(@RequestParam(defaultValue = "5000") long millis) throws InterruptedException {
        Thread.sleep(millis);
        return Map.of("result", "completed");
    }

    @GetMapping("/missing")
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public void missing() {
    }
}
