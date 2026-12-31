package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * DWS COMMITTED 写入 Outbox 的单元约束。
 *
 * <p>重点是「输入事实原样透传」与「任何不合法输入都必须让发布事务回滚」：
 * 后者通过断言不产生任何 {@code INSERT} 来证明，因为本类异常会由调用方事务回滚。</p>
 */
@ExtendWith(MockitoExtension.class)
class MeituanDwsAdsTriggerOutboxWriterTest {

    private static final String DWS_DATASET = "dataset.example.dws-meituan-order-status-daily";
    private static final String PUBLICATION_ID = "publication-dws-001";
    private static final String VERSION_ID = "version-dws-001";
    private static final String WRITE_INTENT_ID = "intent-dws-001";
    private static final String STAT_DATE = "2026-12-31";

    @Mock private JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            // 与生产一致：Instant 序列化为 ISO-8601 字符串，而不是 epoch 数值。
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private MeituanDwsAdsTriggerOutboxWriter writer;

    @BeforeEach
    void setUp() {
        writer = new MeituanDwsAdsTriggerOutboxWriter(jdbc, mapper, MeituanDwsAdsTriggerOutboxWriter.DEFAULT_TOPIC);
    }

    @Test
    void ignoresOtherDatasetsWithoutTouchingTheDatabase() {
        writer.enqueueIfMeituanOrderDws(PUBLICATION_ID, "dataset.example.meituan-order", VERSION_ID, WRITE_INTENT_ID);

        verifyNoInteractions(jdbc);
    }

    @Test
    void writesOneOutboxRowCarryingIntentInputFactsVerbatim() throws Exception {
        stubIntent(DwsWindowReference.format(STAT_DATE), digestBytes(STAT_DATE));
        stubNow();
        when(jdbc.update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class)))
                .thenReturn(1);

        writer.enqueueIfMeituanOrderDws(PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(startsWith("INSERT INTO dataset_publication_event_outbox"), args.capture());
        Object[] values = args.getValue();
        assertThat(values[1]).isEqualTo(PUBLICATION_ID);
        assertThat(values[2]).isEqualTo(MeituanDwsAdsTriggerOutboxWriter.DEFAULT_TOPIC);
        assertThat(values[3]).isEqualTo(PUBLICATION_ID);
        assertThat(values[4]).isEqualTo(PUBLICATION_ID);

        String payload = (String) values[5];
        JsonNode envelope = mapper.readTree(payload);
        assertThat(envelope.path("eventType").asText()).isEqualTo("dataset.publication.committed");
        assertThat(envelope.path("schemaVersion").asInt()).isEqualTo(2);
        assertThat(envelope.path("correlationId").asText()).isEqualTo(PUBLICATION_ID);
        assertThat(envelope.path("subject").asText()).isEqualTo("publication/" + PUBLICATION_ID);
        assertThat(envelope.path("payload").path("publicationId").asText()).isEqualTo(PUBLICATION_ID);
        assertThat(envelope.path("payload").path("datasetId").asText()).isEqualTo(DWS_DATASET);
        assertThat(envelope.path("payload").path("datasetVersionId").asText()).isEqualTo(VERSION_ID);
        // 输入事实必须与 dataset_write_intent 一致，不得重新推导成别的日期或摘要。
        assertThat(envelope.path("payload").path("inputManifestRef").asText())
                .isEqualTo(DwsWindowReference.format(STAT_DATE));
        assertThat(envelope.path("payload").path("inputManifestDigest").asText())
                .isEqualTo(DwsWindowReference.version(STAT_DATE));
    }

    @Test
    void emittedEventPassesTheSharedSchemaGate() {
        stubIntent(DwsWindowReference.format(STAT_DATE), digestBytes(STAT_DATE));
        stubNow();
        when(jdbc.update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class)))
                .thenReturn(1);

        writer.enqueueIfMeituanOrderDws(PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(startsWith("INSERT INTO dataset_publication_event_outbox"), args.capture());
        // 生产者必须严格通过自己声明版本的 Schema 校验后才能发布。
        var validated = new EventPayloadSchemaRegistry(mapper).validate((String) args.getValue()[5]);
        assertThat(validated.schemaVersion()).isEqualTo(2);
        assertThat(validated.correlationId()).isEqualTo(PUBLICATION_ID);
    }

    @Test
    void failsClosedWhenIntentInputRefIsMissing() {
        stubIntent(null, digestBytes(STAT_DATE));

        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderDws(
                PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_INPUT_FACTS_INCOMPLETE);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void failsClosedWhenIntentRowDoesNotExist() {
        when(jdbc.query(contains("FROM dataset_write_intent"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(WRITE_INTENT_ID)))
                .thenAnswer(invocation -> {
                    org.springframework.jdbc.core.ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.next()).thenReturn(false);
                    return extractor.extractData(rs);
                });

        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderDws(
                PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_INPUT_FACTS_INCOMPLETE);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void failsClosedWhenInputRefIsNotAValidWindow() {
        stubIntent("dws-window://2026-02-30", digestBytes(STAT_DATE));

        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderDws(
                PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_INPUT_MANIFEST_DIGEST_INVALID);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void failsClosedWhenStoredDigestDoesNotMatchTheWindow() {
        // 库中摘要属于 2026-12-26，而 ref 指向 2026-12-31：下游执行器会拒绝，必须提前失败。
        stubIntent(DwsWindowReference.format(STAT_DATE), digestBytes("2026-12-26"));

        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderDws(
                PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_WINDOW_DIGEST_MISMATCH);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void failsClosedWhenDigestIsNotSha256Length() {
        stubIntent(DwsWindowReference.format(STAT_DATE), new byte[16]);

        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderDws(
                PUBLICATION_ID, DWS_DATASET, VERSION_ID, WRITE_INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_INPUT_FACTS_INCOMPLETE);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void rejectsBlankTopicAtConstruction() {
        assertThatThrownBy(() -> new MeituanDwsAdsTriggerOutboxWriter(jdbc, mapper, " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void stubIntent(String ref, byte[] digest) {
        when(jdbc.query(contains("FROM dataset_write_intent"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(WRITE_INTENT_ID)))
                .thenAnswer(invocation -> {
                    org.springframework.jdbc.core.ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.next()).thenReturn(true);
                    when(rs.getString("input_manifest_ref")).thenReturn(ref);
                    when(rs.getBytes("input_manifest_digest")).thenReturn(digest);
                    return extractor.extractData(rs);
                });
    }

    private void stubNow() {
        when(jdbc.queryForObject(eq("SELECT UTC_TIMESTAMP(6)"), any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    RowMapper<?> rowMapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getTimestamp(1)).thenReturn(java.sql.Timestamp.from(Instant.now()));
                    return rowMapper.mapRow(rs, 0);
                });
    }

    private static byte[] digestBytes(String statDate) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(
                    DwsWindowReference.canonicalWindowJson(statDate).getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
