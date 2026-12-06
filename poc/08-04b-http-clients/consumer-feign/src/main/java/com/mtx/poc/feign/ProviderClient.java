package com.mtx.poc.feign;

import java.util.Map;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "poc-provider", path = "/api")
public interface ProviderClient {
    @GetMapping("/ping")
    Map<String, String> ping(@RequestHeader("X-Trace-Id") String traceId);

    @PostMapping("/echo")
    Map<String, Object> echo(@RequestBody Map<String, Object> body);

    @GetMapping("/fail")
    Map<String, String> fail();

    @GetMapping("/slow")
    Map<String, String> slow(@RequestParam("millis") long millis);

    @GetMapping("/missing")
    Map<String, String> missing();
}
