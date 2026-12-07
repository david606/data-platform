package com.mtx.dataplatform.it.provider;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RefreshScope
public class ProviderConfigController {

    private final String banner;

    public ProviderConfigController(
            @Value("${mtx.integration.provider-banner:missing}") String banner) {
        this.banner = banner;
    }

    @GetMapping("/config/probe")
    public Map<String, String> config() {
        return Map.of("application", "http-client-test-provider", "banner", banner);
    }
}
