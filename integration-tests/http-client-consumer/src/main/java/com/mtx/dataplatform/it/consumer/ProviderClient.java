package com.mtx.dataplatform.it.consumer;

import org.springframework.web.service.annotation.GetExchange;

import java.util.Map;

public interface ProviderClient {
    @GetExchange("/internal/probe")
    Map<String, String> probe();
}
