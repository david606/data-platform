package com.mtx.dataplatform.ingestion.internalauth;

import com.mtx.dataplatform.contracts.auth.InternalServiceAuthentication;
import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import com.mtx.dataplatform.ingestion.event.IngestionReceipt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 原始报文读取入口的 HTTP 方法认证边界测试。
 *
 * <p><b>为什么需要这个类</b>：{@code RawPayloadAuthenticationFilter} 早期只在
 * {@code shouldNotFilter} 中放行 GET，导致 HEAD（以及任何非 GET 方法）跳过认证。
 * 本类用 {@link MockitoSpyBean} 监视 {@code IngestionEventService.loadRawPayload}，
 * 直接验证「未授权请求是否真的触发了原始报文读取」——只看 HTTP 状态码不足以证明没有读库。</p>
 *
 * <p><b>数据</b>：每个用例自建一行真实 ingestion 记录（合成内容，无 PII），
 * 因此「存在但未授权」与「不存在」两种 404 可以被区分验证。</p>
 *
 * <p><b>策略</b>：原始报文读取接口<b>只支持 GET</b>。HEAD 与其他方法一律拒绝且不读取，
 * 不为兼容而扩大接口能力。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.internal-auth.worker-token=" + RawPayloadMethodBoundaryIntegrationTest.SYNTHETIC_TOKEN
})
@AutoConfigureMockMvc
class RawPayloadMethodBoundaryIntegrationTest {

    static final String SYNTHETIC_TOKEN = "synthetic-ingestion-worker-token";
    private static final String SERVICE_ID_HEADER = "X-Service-Id";
    private static final String TOKEN_HEADER = InternalServiceAuthentication.SERVICE_TOKEN_HEADER;
    private static final String WORKER = InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    /**
     * 监视真实服务实现：既保留真实数据库读取，又能断言它是否被调用。
     */
    @MockitoSpyBean private IngestionEventService service;

    private String sourceId;
    private String recordId;

    @BeforeEach
    void createExistingRecord() {
        sourceId = "method-it-" + UUID.randomUUID().toString().replace("-", "");
        byte[] original = "{\"orderId\":\"method-probe-1\",\"amount\":1.00}".getBytes(StandardCharsets.UTF_8);
        IngestionReceipt receipt = service.ingest(sourceId, "method-store-001", "method-event-1",
                BusinessEventType.ORDER, Instant.parse("2026-12-20T00:00:00Z"),
                "application/json; charset=utf-8", "corr-" + sourceId, original);
        recordId = receipt.ingestionId();
        clearInvocations(service);
    }

    @AfterEach
    void cleanFixtures() {
        if (sourceId == null) return;
        List<String> eventIds = jdbc.query(
                "SELECT event_id FROM ingestion_record WHERE source_id = ?",
                (rs, rowNum) -> rs.getString(1), sourceId);
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM ingestion_event_outbox WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM ingestion_record WHERE event_id = ?", eventId);
        }
    }

    private String uri() {
        return "/internal/ingestion/records/" + recordId + "/raw-payload";
    }

    private void assertNeverRead() {
        verify(service, never()).loadRawPayload(anyString());
    }

    // ---------- 1. 无令牌 GET → 拒绝且不读取 ----------

    @Test
    void getWithoutTokenIsRejectedAndDoesNotRead() throws Exception {
        mockMvc.perform(get(uri()).header(SERVICE_ID_HEADER, WORKER))
                .andExpect(status().isUnauthorized());

        assertNeverRead();
    }

    // ---------- 2. 无令牌 HEAD → 拒绝且不读取（修复前：200，完全绕过） ----------

    @Test
    void headWithoutTokenIsRejectedAndDoesNotRead() throws Exception {
        mockMvc.perform(head(uri()).header(SERVICE_ID_HEADER, WORKER))
                .andExpect(status().isMethodNotAllowed());

        assertNeverRead();
    }

    // ---------- 3. 有效令牌 + 授权身份 GET → 正常读取 ----------

    @Test
    void authorizedGetReadsThePayload() throws Exception {
        mockMvc.perform(get(uri()).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isOk());

        verify(service).loadRawPayload(recordId);
    }

    // ---------- 4. 有效令牌 + 未授权身份 GET → 拒绝且不读取 ----------

    @Test
    void unauthorizedServiceGetIsRejectedAndDoesNotRead() throws Exception {
        mockMvc.perform(get(uri()).header(SERVICE_ID_HEADER, "task-control").header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isNotFound());

        assertNeverRead();
    }

    // ---------- 5. 有效令牌 + 授权身份 HEAD → 不得绕过认证 ----------

    @Test
    void authorizedHeadIsRejectedByPolicyAndDoesNotRead() throws Exception {
        // 明确策略：本接口只支持 GET。HEAD 即使凭证与身份都合法也不读取。
        mockMvc.perform(head(uri()).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isMethodNotAllowed());

        assertNeverRead();
    }

    // ---------- 6. 有效令牌 + 未授权身份 HEAD → 拒绝且不读取 ----------

    @Test
    void unauthorizedServiceHeadIsRejectedAndDoesNotRead() throws Exception {
        // 方法检查先于身份授权：HEAD 一律 405，不会因身份不同而走进不同分支。
        mockMvc.perform(head(uri()).header(SERVICE_ID_HEADER, "task-control").header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isMethodNotAllowed());

        assertNeverRead();
    }

    // ---------- 7. 不支持的 HTTP 方法 → 不读取 ----------

    @Test
    void unsupportedMethodsDoNotReadThePayload() throws Exception {
        assertUnsupportedDoesNotRead(post(uri()));
        assertUnsupportedDoesNotRead(patch(uri()));
    }

    private void assertUnsupportedDoesNotRead(MockHttpServletRequestBuilder request) throws Exception {
        // 不支持的方法一律 405，且不读取——即使携带有效凭证也不放行。
        mockMvc.perform(request.header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isMethodNotAllowed());
        assertNeverRead();
        clearInvocations(service);
    }

    // ---------- 8. 空令牌 HEAD → 拒绝且不读取 ----------

    @Test
    void blankTokenHeadIsRejectedAndDoesNotRead() throws Exception {
        mockMvc.perform(head(uri()).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, "   "))
                .andExpect(status().isMethodNotAllowed());

        assertNeverRead();
    }

    // ---------- 9. 错误令牌 HEAD → 拒绝且不读取 ----------

    @Test
    void wrongTokenHeadIsRejectedAndDoesNotRead() throws Exception {
        mockMvc.perform(head(uri()).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, "wrong-token"))
                .andExpect(status().isMethodNotAllowed());

        assertNeverRead();
    }

    // ---------- 10. 认证先于资源存在性：不存在 id 的 HEAD 也不得读取 ----------

    @Test
    void headForUnknownRecordWithoutTokenIsRejectedBeforeLookup() throws Exception {
        String unknown = "/internal/ingestion/records/" + UUID.randomUUID() + "/raw-payload";

        mockMvc.perform(head(unknown).header(SERVICE_ID_HEADER, WORKER))
                .andExpect(status().isMethodNotAllowed());

        assertNeverRead();
    }
}
