package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 通过真实适配器验证美团订单输出类型的完整写入编排（不连接 MySQL / Doris）。
 *
 * <p>这是「B1 NULL 支持真的接通了」的关键证据：只有走
 * {@link DorisWorkerOutputWriterAdapter} 才能证明「可空声明 → 可空解析入口 → 可空规范化 →
 * Manifest 摘要」这条链路是连贯的，而单独测试 Writer 只能证明局部。</p>
 *
 * <p>MySQL 不可变登记与 Doris 物理表由 Mock 替代；真实存储路径见
 * {@code DorisMeituanOrderWriterAdapterIntegrationTest}（由 {@code DORIS_IT_ENABLED} 门控）。</p>
 */
class DorisWorkerOutputWriterAdapterMeituanOrderTest {

    private static final String DIGEST = "a".repeat(64);
    private static final String TASK_ID = "task-meituan-1";
    private static final String ATTEMPT_ID = "attempt-meituan-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisMeituanOrderWriter dorisWriter;
    private WorkerOutputRegistrationRepository registrations;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisMeituanOrderWriter.class);
        registrations = mock(WorkerOutputRegistrationRepository.class);

        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsMeituanOrderOutputTypeWriter(dorisWriter, mapper)));
        adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class),
                registry,
                registrations,
                new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), mapper),
                mapper);
        manifestPath = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
    }

    /** 可空列全为 null 的正文：这是 B1 支持的核心场景。 */
    private static String nullableOutput() {
        return """
                {"output_type":"ODS_MEITUAN_ORDER_V1","rows":[{
                  "callback_type":"441","order_id":"9000000000000000001",
                  "source_app_id":"10001","poi_code":"2000001","poi_name":null,
                  "raw_status":"2","raw_pay_type":"2",
                  "total_amount_yuan":"17.25","original_amount_yuan":"33.45","shipping_fee_yuan":"3.70",
                  "online_payment_cent":null,"poi_receive_cent":null,
                  "logistics_fee_cent":null,"platform_service_fee_cent":null,
                  "item_count":"4",
                  "order_created_at":"2026-12-06T06:43:23Z",
                  "source_event_at":"2026-12-06T06:43:35Z",
                  "source_updated_at":null,
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
    }

    private static OdsMeituanOrderRow expectedRow() {
        return new OdsMeituanOrderRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "441", "9000000000000000001", "10001", "2000001", null,
                "2", "2", "17.25", "33.45", "3.70",
                null, null, null, null, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", null,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void persistsRowWithNullsAndWritesManifestWithCanonicalDigest() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanOrderWriter.ReadResult.notFound());
        List<OdsMeituanOrderRow> inserted = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(OdsMeituanOrderRow.class));
        // 写入后读回确认必须返回同一行，否则适配器会判定失败。
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanOrderWriter.ReadResult.notFound())
                .thenReturn(DorisMeituanOrderWriter.ReadResult.found(expectedRow()));

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, nullableOutput());

        // ① 物理插入恰好一次，且可空列是 null 而不是 0 / ""。
        assertThat(inserted).hasSize(1);
        assertThat(inserted.getFirst().onlinePaymentCent()).isNull();
        assertThat(inserted.getFirst().poiName()).isNull();

        // ② MySQL 不可变登记发生在物理写入之前。
        verify(registrations).register(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, nullableOutput());

        // ③ Manifest 成员必须携带本类型的 Schema/Profile/摘要与行数、字节数。
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_meituan_order");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-meituan-order");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-example-meituan-order-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_meituan_order/"
                        + TASK_ID + "/" + ATTEMPT_ID + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION);
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsMeituanOrderRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedRow().canonicalBytes().length);
        assertThat(artifact.manifestDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void skipsInsertWhenTheSameClaimContentAlreadyExists() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanOrderWriter.ReadResult.found(expectedRow()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, nullableOutput());

        // 重试幂等：已存在且内容相同 → 不重复插入。
        verify(dorisWriter, never()).write(any(OdsMeituanOrderRow.class));
        assertThat(manifestPath).exists();
    }

    @Test
    void rejectsDifferentContentForTheSameClaim() {
        OdsMeituanOrderRow changed = new OdsMeituanOrderRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "441", "9000000000000000001", "10001", "2000001", null,
                "2", "2", "99.99", "33.45", "3.70",
                null, null, null, null, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", null,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanOrderWriter.ReadResult.found(changed));

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, nullableOutput()))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        verify(dorisWriter, never()).write(any(OdsMeituanOrderRow.class));
    }

    @Test
    void rejectsNullForRequiredColumnBeforeAnyPersistence() {
        String withNullStatus = nullableOutput().replace("\"raw_status\":\"2\"", "\"raw_status\":null");

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, withNullStatus))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ODS_MEITUAN_ORDER_OUTPUT_ROW_FIELD_REQUIRED:raw_status");
        // 解析失败必须发生在登记与物理写入之前，不能留下半成品。
        verify(registrations, never()).register(anyString(), anyString(), anyLong(), anyLong(), anyString());
        verify(dorisWriter, never()).write(any(OdsMeituanOrderRow.class));
    }
}
