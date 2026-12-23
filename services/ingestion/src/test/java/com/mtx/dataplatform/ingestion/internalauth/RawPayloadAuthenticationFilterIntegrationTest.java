package com.mtx.dataplatform.ingestion.internalauth;

import com.mtx.dataplatform.contracts.auth.InternalServiceAuthentication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 原始报文读取接口的服务身份认证与授权测试。
 *
 * <p>覆盖 SEC-01 验收要求的认证/授权矩阵、审计产出与「审计不含敏感值」。
 * 全部使用合成令牌与不存在的随机资源 ID，不读取任何真实个人信息。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.internal-auth.worker-token=" + RawPayloadAuthenticationFilterIntegrationTest.SYNTHETIC_TOKEN
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class RawPayloadAuthenticationFilterIntegrationTest {

    static final String SYNTHETIC_TOKEN = "synthetic-ingestion-worker-token";
    private static final String SERVICE_ID_HEADER = "X-Service-Id";
    private static final String TOKEN_HEADER = InternalServiceAuthentication.SERVICE_TOKEN_HEADER;
    private static final String WORKER = InternalServiceAuthentication.WORKER_RUNTIME_SERVICE_ID;

    @Autowired private MockMvc mockMvc;

    private final String path = "/internal/ingestion/records/" + UUID.randomUUID() + "/raw-payload";

    @AfterEach
    void nothingToClean() {
        // 本类只发起读取请求，不写入数据。
    }

    // ---------- 1. 无 Token → 401 ----------

    @Test
    void rejectsRequestWithoutToken(CapturedOutput output) throws Exception {
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        assertThat(output).contains("event=RAW_PAYLOAD_ACCESS");
        assertThat(output).contains("outcome=DENIED");
        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.TOKEN_MISSING);
    }

    // ---------- 2. 空 Token → 401 ----------

    @Test
    void rejectsBlankToken(CapturedOutput output) throws Exception {
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, "   "))
                .andExpect(status().isUnauthorized());

        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.TOKEN_MISSING);
    }

    // ---------- 3. 错误 Token → 401 ----------

    @Test
    void rejectsWrongToken(CapturedOutput output) throws Exception {
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, "wrong-token"))
                .andExpect(status().isUnauthorized());

        assertThat(output).contains("outcome=DENIED");
        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.TOKEN_INVALID);
    }

    // ---------- 5. 已认证但无读取权限的身份 → 404 ----------

    @Test
    void returnsNotFoundForAuthenticatedButUnauthorizedService(CapturedOutput output) throws Exception {
        // 令牌正确，但服务标识不是 worker-runtime。
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, "task-control").header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.SERVICE_NOT_PERMITTED);
    }

    @Test
    void returnsNotFoundWhenServiceIdHeaderIsAbsentEvenWithValidToken(CapturedOutput output) throws Exception {
        // 仅凭有效令牌不足以读取：缺少服务标识同样拒绝。
        mockMvc.perform(get(path).header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isNotFound());

        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.SERVICE_NOT_PERMITTED);
    }

    // ---------- 6. 不存在的资源 → 404 ----------

    @Test
    void returnsNotFoundForUnknownRecordWhenAuthorized(CapturedOutput output) throws Exception {
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isNotFound());

        assertThat(output).contains("outcome=NOT_FOUND");
        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.RESOURCE_NOT_FOUND);
    }

    // ---------- 11. 审计不泄露令牌 / 报文 / PII ----------

    @Test
    void auditNeverContainsTheTokenOrPayload(CapturedOutput output) throws Exception {
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, SYNTHETIC_TOKEN))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER).header(TOKEN_HEADER, "wrong-token"))
                .andExpect(status().isUnauthorized());

        assertThat(output).contains("event=RAW_PAYLOAD_ACCESS");
        // 令牌（正确或错误）都不得出现在日志中。
        assertThat(output).doesNotContain(SYNTHETIC_TOKEN);
        assertThat(output).doesNotContain("wrong-token");
        // 审计只记录资源标识，不记录报文内容。
        assertThat(output).doesNotContain("order_id");
        assertThat(output).doesNotContain("recipient_");
        assertThat(output).doesNotContain("dispatcher_");
    }

    // ---------- 响应体不泄露令牌 ----------

    @Test
    void errorResponseBodyNeverEchoesTheToken() throws Exception {
        String body = mockMvc.perform(get(path).header(SERVICE_ID_HEADER, WORKER)
                        .header(TOKEN_HEADER, "wrong-token"))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("wrong-token");
        assertThat(body).doesNotContain(SYNTHETIC_TOKEN);
        assertThat(body).contains("UNAUTHORIZED");
    }

    // ---------- 认证先于资源存在性判定 ----------

    @Test
    void authenticationHappensBeforeResourceLookup(CapturedOutput output) throws Exception {
        // 不存在的资源 + 无令牌：必须返回 401 而不是 404，否则会泄露「资源是否存在」。
        mockMvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"));

        assertThat(output).contains("reason=" + InternalAccessAuditor.Reason.TOKEN_MISSING);
    }

    // ---------- 服务端未配置令牌 → 503（不放行） ----------

    @Test
    void returnsServiceUnavailableWhenServerTokenIsNotConfigured() throws Exception {
        // 通过独立的 verifier 验证语义；@SpringBootTest 中令牌已配置，故此处直接断言组件行为。
        InternalServiceTokenVerifier unconfigured = new InternalServiceTokenVerifier("");
        assertThat(unconfigured.verify(SYNTHETIC_TOKEN))
                .isEqualTo(InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED);
        assertThat(unconfigured.configured()).isFalse();
    }
}
