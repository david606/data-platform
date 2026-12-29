package com.mtx.dataplatform.ingestion.source.fuiou;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.fuiou.payment.callback-secret=synthetic-payment-secret-not-from-fuiou",
        "ingestion.fuiou.payment.request-url=/payment/store-push",
        "ingestion.fuiou.payment.require-signature=true"
})
@AutoConfigureMockMvc
class FuiouPaymentPushControllerIntegrationTest {

    private static final String PATH = "/payment/store-push";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void cleanFixtures() {
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record WHERE source_id = 'fuiou-payment-push')
                """);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id = 'fuiou-payment-push'");
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id = 'fuiou-payment-push'");
    }

    @Test
    @DisplayName("成功路径 HTTP 200 + resultCode=000000")
    void successfulPushReturnsFuiouOkAck() throws Exception {
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(FuiouPaymentPushSamples.signed("payment-push-paystate-1.json")))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"resultCode\":\"000000\",\"resultMsg\":\"成功\"}"));
    }

    @Test
    @DisplayName("验签失败 HTTP 200 + resultCode=999999")
    void badSignatureReturnsFuiouFailAck() throws Exception {
        byte[] body = "{\"paySsn\":\"x\",\"keySign\":\"ffffffffffffffffffffffffffffffff\"}".getBytes();
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"resultCode\":\"999999\",\"resultMsg\":\"verify sign failed.\"}"));
    }
}
