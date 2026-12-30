package com.mtx.dataplatform.ingestion.source.jd;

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

/**
 * 京东入口：路径对齐旧系统，ACK 为 code/msg/data。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.jd.app-secret=0123456789abcdef0123456789abcdef",
        "ingestion.jd.app-key=jd-test-app-key",
        "ingestion.jd.request-url=/jd/djsw/newOrder",
        "ingestion.jd.require-signature=true"
})
@AutoConfigureMockMvc
class JdNewOrderControllerIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void cleanFixtures() {
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record WHERE source_id IN (
                        'jd-waimai-new-order','jd-waimai-order-detail-query'))
                """);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id IN ('jd-waimai-new-order','jd-waimai-order-detail-query')");
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id IN ('jd-waimai-new-order','jd-waimai-order-detail-query')");
    }

    @Test
    @DisplayName("成功路径 HTTP 200 + code=0")
    void successfulNewOrderReturnsJdOkAck() throws Exception {
        mockMvc.perform(post("/jd/djsw/newOrder")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(JdNewOrderSamples.signedPlainForm()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"code\":\"0\",\"msg\":\"success\",\"data\":\"\"}"));
    }

    @Test
    @DisplayName("验签失败仍返回成功 ACK")
    void badSignatureReturnsJdSuccessAck() throws Exception {
        mockMvc.perform(post("/jd/djsw/newOrder")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(JdNewOrderSamples.tamperedSignForm()))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"code\":\"0\",\"msg\":\"success\",\"data\":\"\"}"));
    }

    @Test
    @DisplayName("pushDeliveryStatus 明确拒绝，不伪装成功 ACK")
    void deliveryStatusIsRejected() throws Exception {
        mockMvc.perform(post("/jd/djsw/pushDeliveryStatus")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(JdNewOrderSamples.signedPlainForm()))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"code\":\"-10000\",\"msg\":\"business retry\",\"data\":\"\"}"));
    }
}
