package com.mtx.dataplatform.ingestion.internalauth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link InternalServiceTokenVerifier} 的单元测试。
 *
 * <p>全部使用合成令牌，不涉及任何真实凭证。不连接数据库、不发起 HTTP 请求。</p>
 */
class InternalServiceTokenVerifierTest {

    private static final String TOKEN = "synthetic-worker-ingestion-token";

    @Test
    void verifiesMatchingToken() {
        InternalServiceTokenVerifier verifier = new InternalServiceTokenVerifier(TOKEN);

        assertThat(verifier.configured()).isTrue();
        assertThat(verifier.verify(TOKEN)).isEqualTo(InternalServiceTokenVerifier.Verdict.VERIFIED);
    }

    @Test
    void rejectsMissingToken() {
        InternalServiceTokenVerifier verifier = new InternalServiceTokenVerifier(TOKEN);

        assertThat(verifier.verify(null)).isEqualTo(InternalServiceTokenVerifier.Verdict.MISSING);
        assertThat(verifier.verify("")).isEqualTo(InternalServiceTokenVerifier.Verdict.MISSING);
        assertThat(verifier.verify("   ")).isEqualTo(InternalServiceTokenVerifier.Verdict.MISSING);
    }

    @Test
    void rejectsWrongToken() {
        InternalServiceTokenVerifier verifier = new InternalServiceTokenVerifier(TOKEN);

        assertThat(verifier.verify("wrong-token")).isEqualTo(InternalServiceTokenVerifier.Verdict.REJECTED);
        // 前缀相同也必须拒绝：不能因部分匹配而放行。
        assertThat(verifier.verify(TOKEN.substring(0, TOKEN.length() - 1)))
                .isEqualTo(InternalServiceTokenVerifier.Verdict.REJECTED);
    }

    @Test
    void reportsNotConfiguredWhenServerTokenIsAbsent() {
        for (String blank : new String[] {null, "", "   "}) {
            InternalServiceTokenVerifier verifier = new InternalServiceTokenVerifier(blank);
            assertThat(verifier.configured()).isFalse();
            // 未配置时任何输入都不得被判为 VERIFIED。
            assertThat(verifier.verify(null)).isEqualTo(InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED);
            assertThat(verifier.verify(blank)).isEqualTo(InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED);
            assertThat(verifier.verify(TOKEN)).isEqualTo(InternalServiceTokenVerifier.Verdict.NOT_CONFIGURED);
        }
    }

    @Test
    void authorizesOnlyWorkerRuntimeToReadRawPayload() {
        InternalServiceTokenVerifier verifier = new InternalServiceTokenVerifier(TOKEN);

        assertThat(verifier.mayReadRawPayload("worker-runtime")).isTrue();
        assertThat(verifier.mayReadRawPayload("task-control")).isFalse();
        assertThat(verifier.mayReadRawPayload("gateway")).isFalse();
        assertThat(verifier.mayReadRawPayload(null)).isFalse();
        assertThat(verifier.mayReadRawPayload("")).isFalse();
        assertThat(verifier.mayReadRawPayload("WORKER-RUNTIME")).isFalse();
    }
}
