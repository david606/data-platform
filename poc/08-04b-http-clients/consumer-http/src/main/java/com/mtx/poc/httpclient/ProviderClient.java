package com.mtx.poc.httpclient;

import java.util.Map;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

public interface ProviderClient {
    @GetExchange("/api/ping")
    Map<String, String> ping(@RequestHeader("X-Trace-Id") String traceId);

    @PostExchange("/api/echo")
    Map<String, Object> echo(@RequestBody Map<String, Object> body);

    @GetExchange("/api/fail")
    Map<String, String> fail();

    @GetExchange("/api/slow")
    Map<String, String> slow(@RequestParam("millis") long millis);

    @GetExchange("/api/missing")
    Map<String, String> missing();
}
