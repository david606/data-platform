package com.mtx.dataplatform.ingestion.source.taobao;

import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

/**
 * 退款查询 ingest 失败时通知 ACK 失败；相同通知重投可补齐查询任务。
 * Worker 查询执行失败不在本测试范围内：ACK 发生在 ingest 提交之后。
 *
 * <p>证据等级 {@code SYNTHETIC_TEST}。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.taobao.app-secret=synthetic-secret-not-from-taobao",
        "ingestion.taobao.request-url=/internal/ingestion/taobao/callbacks/order-effective",
        "ingestion.taobao.require-signature=true"
})
class TaobaoRefundQueryIngestRecoveryIntegrationTest {

    private static final String SECRET = "synthetic-secret-not-from-taobao";
    private static final String JSON = "application/json; charset=utf-8";
    private static final String OBSERVATION_SOURCE = "taobao-shangou-order";
    private static final String REFUND_QUERY_SOURCE = "taobao-shangou-refund-food-query";

    @Autowired private TaobaoCallbackService service;
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private IngestionEventService ingestion;

    @AfterEach
    void cleanFixtures() {
        reset(ingestion);
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record
                    WHERE source_id IN (?, ?))
                """, OBSERVATION_SOURCE, REFUND_QUERY_SOURCE);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id IN (?, ?)",
                OBSERVATION_SOURCE, REFUND_QUERY_SOURCE);
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id IN (?, ?)",
                OBSERVATION_SOURCE, REFUND_QUERY_SOURCE);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款查询 ingest 失败返回 fail.，重投可补齐且不影响已成功的 217")
    void refundQueryIngestFailureIsRecoveredOnRetry() {
        service.handle(JSON, TaobaoSignatureVerifierSyntheticTest.signedBody(
                TaobaoCallbackParserTest.unsigned217(), SECRET));
        AtomicBoolean failOnce = new AtomicBoolean(true);
        doAnswer(invocation -> {
            String sourceId = invocation.getArgument(0);
            if (REFUND_QUERY_SOURCE.equals(sourceId) && failOnce.compareAndSet(true, false)) {
                throw new IllegalStateException("TAOBAO_REFUND_QUERY_INGEST_SYNTHETIC_FAILURE");
            }
            return invocation.callRealMethod();
        }).when(ingestion).ingest(anyString(), anyString(), anyString(), any(), any(),
                anyString(), anyString(), any());

        byte[] refund = TaobaoSignatureVerifierSyntheticTest.signedBody(
                TaobaoCallbackParserTest.unsignedRefund(33), SECRET);
        var first = service.handle(JSON, refund);
        assertThat(first.acknowledged()).isFalse();
        assertThat(first.ackBody()).isEqualTo("{\"message\":\"fail.\"}");
        assertThat(count(REFUND_QUERY_SOURCE, "8097180360010136914:33:2000")).isEqualTo(0);
        assertThat(count(OBSERVATION_SOURCE, "8097180360010136914:217:1000")).isEqualTo(1);

        var second = service.handle(JSON, refund);
        assertThat(second.acknowledged()).isTrue();
        assertThat(count(REFUND_QUERY_SOURCE, "8097180360010136914:33:2000")).isEqualTo(1);
        assertThat(count(OBSERVATION_SOURCE, "8097180360010136914:217:1000")).isEqualTo(1);
    }

    private int count(String sourceId, String sourceEventId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, sourceId, sourceEventId);
        return count == null ? 0 : count;
    }
}
