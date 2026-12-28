package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanDeliveryWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanDeliveryOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证配送输出类型经适配器写入时，单行 Manifest 证据与可空 logistics_code 保持一致。
 */
class DorisWorkerOutputWriterAdapterMeituanDeliveryTest {

    private static final String DIGEST = "a".repeat(64);
    private static final String TASK_ID = "task-meituan-delivery-1";
    private static final String ATTEMPT_ID = "attempt-meituan-delivery-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisMeituanDeliveryWriter dorisWriter;
    private WorkerOutputRegistrationRepository registrations;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisMeituanDeliveryWriter.class);
        registrations = mock(WorkerOutputRegistrationRepository.class);
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsMeituanDeliveryOutputTypeWriter(dorisWriter, mapper)));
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

    private static String output() {
        return """
                {"output_type":"ODS_MEITUAN_DELIVERY_V1","rows":[{
                  "callback_type":"440","order_id":"9000000000000000006",
                  "source_app_id":"10001","poi_code":"2000005",
                  "raw_logistics_status":"20","logistics_code":null,
                  "logistics_status_at":"2026-12-06T06:43:30Z",
                  "source_event_at":"2026-12-06T06:43:30Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
    }

    private static OdsMeituanDeliveryRow expectedRow() {
        return new OdsMeituanDeliveryRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "440", "9000000000000000006", "10001", "2000005",
                "20", null,
                "2026-12-06T06:43:30Z", "2026-12-06T06:43:30Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void persistsSingleRowWithNullLogisticsCodeAndCanonicalManifest() throws Exception {
        List<OdsMeituanDeliveryRow> inserted = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(OdsMeituanDeliveryRow.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanDeliveryWriter.ReadResult.notFound())
                .thenReturn(DorisMeituanDeliveryWriter.ReadResult.found(expectedRow()));

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        assertThat(inserted).hasSize(1);
        assertThat(inserted.getFirst().rawLogisticsStatus()).isEqualTo("20");
        assertThat(inserted.getFirst().logisticsCode()).isNull();

        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_meituan_delivery");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-meituan-delivery");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-example-meituan-delivery-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_meituan_delivery/"
                        + TASK_ID + "/" + ATTEMPT_ID + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION);
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsMeituanDeliveryRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedRow().canonicalBytes().length);
        assertThat(artifact.manifestDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void skipsInsertWhenTheSameClaimContentAlreadyExists() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanDeliveryWriter.ReadResult.found(expectedRow()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        verify(dorisWriter, never()).write(any(OdsMeituanDeliveryRow.class));
        assertThat(manifestPath).exists();
    }
}
