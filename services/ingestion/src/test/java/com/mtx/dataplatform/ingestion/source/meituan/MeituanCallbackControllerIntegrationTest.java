package com.mtx.dataplatform.ingestion.source.meituan;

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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 美团回调 HTTP 入口的契约验证：原始字节接收、form Content-Type、ACK 响应体。
 *
 * <p>证据等级：报文来自 {@code VERIFIED_SAMPLE}，签名为 {@code SYNTHETIC_TEST}。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.meituan.consumer-secret=synthetic-secret-not-from-meituan",
        "ingestion.meituan.request-url=https://callback.example.test/internal/ingestion/meituan/callbacks/order-status",
        "ingestion.meituan.require-signature=true"
})
@AutoConfigureMockMvc
class MeituanCallbackControllerIntegrationTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final String SECRET = "synthetic-secret-not-from-meituan";
    private static final String URL = "https://callback.example.test/internal/ingestion/meituan/callbacks/order-status";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void cleanFixtures() {
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record WHERE source_id LIKE 'meituan-waimai-%')
                """);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id LIKE 'meituan-waimai-%'");
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE request_uri = ?", URL);
    }

    private static byte[] signedSample() throws IOException {
        byte[] body = Files.readAllBytes(SAMPLES.resolve("order/non-accepting-order-status-2.form"));
        String text = new String(body, StandardCharsets.UTF_8);
        String signature = new MeituanSignatureVerifier(SECRET)
                .sign(URL, MeituanFormDecoder.decode(body));
        return text.replace("sig=REDACTED", "sig=" + signature).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("成功路径返回 HTTP 200 + {\"data\":\"ok\"}（美团只认 data 字段）")
    void successfulCallbackReturnsOkAck() throws Exception {
        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/order-status")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(signedSample()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"data\":\"ok\"}"));
    }

    @Test
    @DisplayName("失败路径仍返回 HTTP 200，但 data=fail（避免触发重试风暴）")
    void failedCallbackReturnsFailAckWithHttp200() throws Exception {
        byte[] body = Files.readAllBytes(SAMPLES.resolve("order/non-accepting-order-status-2.form"));
        // 未替换 sig（仍是 REDACTED）→ 验签必然失败。
        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/order-status")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"data\":\"fail\"}"));
    }

    @Test
    @DisplayName("配送回调路径返回 HTTP 200 + {\"data\":\"ok\"}")
    void deliveryCallbackReturnsOkAck() throws Exception {
        byte[] body = Files.readAllBytes(SAMPLES.resolve("order/non-accepting-delivery-status.form"));
        String text = new String(body, StandardCharsets.UTF_8);
        String signature = new MeituanSignatureVerifier(SECRET)
                .sign(URL, MeituanFormDecoder.decode(body));
        byte[] signed = text.replace("sig=REDACTED", "sig=" + signature).getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/delivery-status")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(signed))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"data\":\"ok\"}"));
    }

    @Test
    @DisplayName("退款回调路径返回 HTTP 200 + {\"data\":\"ok\"}")
    void refundCallbackReturnsOkAck() throws Exception {
        byte[] body = Files.readAllBytes(SAMPLES.resolve("refund/partial-refund-notify-part.form"));
        String text = new String(body, StandardCharsets.UTF_8);
        String signature = new MeituanSignatureVerifier(SECRET)
                .sign(URL, MeituanFormDecoder.decode(body));
        byte[] signed = text.replace("sig=REDACTED", "sig=" + signature).getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/refund")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(signed))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"data\":\"ok\"}"));
    }

    @Test
    @DisplayName("未知回调路径返回 data=fail")
    void unknownPathReturnsFailAck() throws Exception {
        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/not-a-callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content("order_id=1&sig=x"))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"data\":\"fail\"}"));
    }

    @Test
    @DisplayName("JSON Content-Type 不被该入口接受（美团回调是 form）")
    void jsonContentTypeIsNotAcceptedByThisEntryPoint() throws Exception {
        // consumes 声明为 form，Spring 返回 415，而不是把它当成合法回调。
        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/order-status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @DisplayName("空 body 返回 data=fail 而不是 500")
    void emptyBodyReturnsFailAck() throws Exception {
        mockMvc.perform(post("/internal/ingestion/meituan/callbacks/order-status")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content(new byte[0]))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"data\":\"fail\"}"));
    }
}
