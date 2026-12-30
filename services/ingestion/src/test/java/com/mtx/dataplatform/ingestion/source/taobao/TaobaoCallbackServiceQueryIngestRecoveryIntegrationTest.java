package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * 217 双 ingest 部分失败后的回调重试恢复：观察入站已成功、查询入站失败时，
 * 淘宝侧应收到 fail.，相同回调再次投递须补齐查询任务且不重复写观察。
 *
 * <p>证据等级 {@code SYNTHETIC_TEST}。查询失败由测试桩注入，不是真实平台故障。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.taobao.app-secret=synthetic-secret-not-from-taobao",
        "ingestion.taobao.request-url=/internal/ingestion/taobao/callbacks/order-effective",
        "ingestion.taobao.require-signature=true"
})
class TaobaoCallbackServiceQueryIngestRecoveryIntegrationTest {

    private static final String SECRET = "synthetic-secret-not-from-taobao";
    private static final String JSON = "application/json; charset=utf-8";
    private static final String OBSERVATION_SOURCE = "taobao-shangou-order";
    private static final String QUERY_SOURCE = "taobao-shangou-order-detail-query";
    private static final String SOURCE_EVENT_ID = "8097180360010136914:217:1000";

    @Autowired private TaobaoCallbackService service;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;
    @MockitoSpyBean private IngestionEventService ingestion;

    @BeforeEach
    @AfterEach
    void cleanFixtures() {
        reset(ingestion);
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record
                    WHERE source_id IN (?, ?) AND source_event_id = ?)
                """, OBSERVATION_SOURCE, QUERY_SOURCE, SOURCE_EVENT_ID);
        jdbc.update("""
                DELETE FROM ingestion_record
                WHERE source_id IN (?, ?) AND source_event_id = ?
                """, OBSERVATION_SOURCE, QUERY_SOURCE, SOURCE_EVENT_ID);
        jdbc.update("""
                DELETE FROM ingestion_source_raw_callback
                WHERE source_id IN (?, ?) AND business_key = ?
                """, OBSERVATION_SOURCE, QUERY_SOURCE, "8097180360010136914");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 查询 ingest 失败后相同回调重试可补齐，且 217 观察不重复写入")
    void queryIngestFailureIsRecoveredOnSameCallbackRetry() throws Exception {
        AtomicBoolean failQueryOnce = new AtomicBoolean(true);
        doAnswer(invocation -> {
            String sourceId = invocation.getArgument(0);
            if (QUERY_SOURCE.equals(sourceId) && failQueryOnce.compareAndSet(true, false)) {
                throw new IllegalStateException("TAOBAO_QUERY_INGEST_SYNTHETIC_FAILURE");
            }
            return invocation.callRealMethod();
        }).when(ingestion).ingest(anyString(), anyString(), anyString(), any(), any(),
                anyString(), anyString(), any());

        byte[] body = TaobaoSignatureVerifierSyntheticTest.signedBody(
                TaobaoCallbackParserTest.unsigned217(), SECRET);

        var first = service.handle(JSON, body);
        assertThat(first.acknowledged()).isFalse();
        assertThat(first.ackBody()).isEqualTo("{\"message\":\"fail.\"}");
        assertThat(first.code()).isEqualTo("TAOBAO_QUERY_INGEST_SYNTHETIC_FAILURE");
        assertThat(countRecords(OBSERVATION_SOURCE)).isEqualTo(1);
        assertThat(countRecords(QUERY_SOURCE)).isEqualTo(0);
        String observationIngestionId = jdbc.queryForObject(
                "SELECT ingestion_id FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                String.class, OBSERVATION_SOURCE, SOURCE_EVENT_ID);

        var second = service.handle(JSON, body);
        assertThat(second.acknowledged()).isTrue();
        assertThat(second.ackBody()).isEqualTo("{\"message\":\"ok\"}");
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(observationIngestionId);
        assertThat(failQueryOnce.get()).isFalse();
        assertThat(countRecords(OBSERVATION_SOURCE)).isEqualTo(1);
        assertThat(countRecords(QUERY_SOURCE)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT record_status FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                String.class, QUERY_SOURCE, SOURCE_EVENT_ID)).isEqualTo("ACCEPTED");
        String queryIngestionId = jdbc.queryForObject(
                "SELECT ingestion_id FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                String.class, QUERY_SOURCE, SOURCE_EVENT_ID);
        assertThat(queryIngestionId).isNotEqualTo(second.ingestionId());
        byte[] queryPayload = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                byte[].class, queryIngestionId);
        assertThat(objectMapper.readTree(queryPayload).path("queryAction").asText()).isEqualTo("getOrder");
    }

    private int countRecords(String sourceId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, sourceId, SOURCE_EVENT_ID);
        return count == null ? 0 : count;
    }
}
