package com.mtx.dataplatform.it.consumer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RefreshScope
public class ConsumerConfigController {

    private final String banner;

    public ConsumerConfigController(
            @Value("${mtx.integration.consumer-banner:missing}") String banner) {
        this.banner = banner;
    }

    @GetMapping("/config/probe")
    public Map<String, String> config() {
        return Map.of("application", "http-client-test-consumer", "banner", banner);
    }
}
