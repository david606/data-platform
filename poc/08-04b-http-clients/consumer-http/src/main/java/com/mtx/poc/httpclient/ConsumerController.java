package com.mtx.poc.httpclient;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/poc")
public class ConsumerController {
    private final ProviderClient client;

    public ConsumerController(ProviderClient client) {
        this.client = client;
    }

    @GetMapping("/probe")
    public Map<String, String> probe(@RequestHeader(value = "X-Trace-Id", defaultValue = "trace-poc") String traceId) {
        return client.ping(traceId);
    }

    @PostMapping("/echo")
    public Map<String, Object> echo(@RequestBody Map<String, Object> body) {
        return client.echo(body);
    }

    @GetMapping("/fail")
    public Map<String, String> fail() {
        return client.fail();
    }

    @GetMapping("/slow")
    public Map<String, String> slow(@RequestParam(defaultValue = "5000") long millis) {
        return client.slow(millis);
    }

    @GetMapping("/missing")
    public Map<String, String> missing() {
        return client.missing();
    }
}
