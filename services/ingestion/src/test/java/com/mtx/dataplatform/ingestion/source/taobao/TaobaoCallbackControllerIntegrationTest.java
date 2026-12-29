package com.mtx.dataplatform.ingestion.source.taobao;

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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 淘宝闪购 217 回调 HTTP 入口的契约验证：JSON 接收与淘宝 ACK。
 *
 * <p>证据等级：报文为 {@code SYNTHETIC_TEST}，签名为合成密钥。不是真实淘宝平台验签。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.taobao.app-secret=synthetic-secret-not-from-taobao",
        "ingestion.taobao.request-url=/internal/ingestion/taobao/callbacks/order-effective",
        "ingestion.taobao.require-signature=true"
})
@AutoConfigureMockMvc
class TaobaoCallbackControllerIntegrationTest {

    private static final String SECRET = "synthetic-secret-not-from-taobao";
    private static final String PATH = "/internal/ingestion/taobao/callbacks/order-effective";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void cleanFixtures() {
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record
                    WHERE source_id IN ('taobao-shangou-order','taobao-shangou-order-detail-query','taobao-shangou-refund-food-query'))
                """);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id IN ('taobao-shangou-order','taobao-shangou-order-detail-query','taobao-shangou-refund-food-query')");
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id IN ('taobao-shangou-order','taobao-shangou-refund-food-query')");
    }

    @Test
    @DisplayName("GET 探测返回 HTTP 200 + {\"message\":\"ok\"}")
    void probeReturnsOkAck() throws Exception {
        mockMvc.perform(get(PATH))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"message\":\"ok\"}"));
    }

    @Test
    @DisplayName("成功路径返回 HTTP 200 + {\"message\":\"ok\"}，不套用美团 ACK")
    void successfulCallbackReturnsTaobaoOkAck() throws Exception {
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(TaobaoSignatureVerifierSyntheticTest.signedBody(
                                TaobaoCallbackParserTest.unsigned217(), SECRET)))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"message\":\"ok\"}"));
    }

    @Test
    @DisplayName("验签失败返回 HTTP 200 + {\"message\":\"400\"}")
    void badSignatureReturns400Ack() throws Exception {
        String unsigned = TaobaoCallbackParserTest.unsigned217();
        byte[] body = (unsigned.substring(0, unsigned.length() - 1)
                + ",\"signature\":\"DEADBEEF\"}").getBytes();
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"message\":\"400\"}"));
    }

    @Test
    @DisplayName("业务校验失败返回 HTTP 200 + {\"message\":\"fail.\"}")
    void businessFailureReturnsFailAck() throws Exception {
        String unsigned = "{\"type\":12,\"message\":\"{\\\"orderId\\\":\\\"1\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-12\"}";
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(TaobaoSignatureVerifierSyntheticTest.signedBody(unsigned, SECRET)))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"message\":\"fail.\"}"));
    }

    @Test
    @DisplayName("空 body 返回 fail. 而不是 500")
    void emptyBodyReturnsFailAck() throws Exception {
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new byte[0]))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"message\":\"fail.\"}"));
    }
}
