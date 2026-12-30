package com.mtx.dataplatform.ingestion.internalauth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 服务端未配置令牌时：503 而非 401，且绝不放行。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.internal-auth.worker-token="
})
@AutoConfigureMockMvc
class UnconfiguredTokenIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Test
    void returnsServiceUnavailableWhenServerHasNoToken() throws Exception {
        mockMvc.perform(get("/internal/ingestion/records/{id}/raw-payload", UUID.randomUUID())
                        .header("X-Service-Id", "worker-runtime")
                        .header("X-Service-Token", "anything"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_UNAVAILABLE"));
    }

    @Test
    void neverAllowsAnonymousAccessWhenUnconfigured() throws Exception {
        mockMvc.perform(get("/internal/ingestion/records/{id}/raw-payload", UUID.randomUUID()))
                .andExpect(status().isServiceUnavailable());
    }
}
