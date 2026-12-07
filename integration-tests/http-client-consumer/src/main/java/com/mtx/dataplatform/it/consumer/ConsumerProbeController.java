package com.mtx.dataplatform.it.consumer;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Exposes the provider client through an HTTP endpoint for end-to-end verification.
 */
@RestController
public class ConsumerProbeController {

    private final ProviderClient providerClient;

    public ConsumerProbeController(ProviderClient providerClient) {
        this.providerClient = providerClient;
    }

    @GetMapping("/internal/test-call")
    public Map<String, String> callProvider() {
        return providerClient.probe();
    }
}
