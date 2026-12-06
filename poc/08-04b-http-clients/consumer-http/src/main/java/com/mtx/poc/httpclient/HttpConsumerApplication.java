package com.mtx.poc.httpclient;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.service.registry.ImportHttpServices;

@SpringBootApplication
@ImportHttpServices(group = "poc-provider", types = ProviderClient.class)
public class HttpConsumerApplication {
    public static void main(String[] args) {
        SpringApplication.run(HttpConsumerApplication.class, args);
    }
}
