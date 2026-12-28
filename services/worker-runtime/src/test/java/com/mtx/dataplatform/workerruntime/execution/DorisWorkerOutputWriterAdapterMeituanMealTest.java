package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanMealWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanMealOutputTypeWriter;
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
 * 验证出餐输出类型经适配器写入时，单行 Manifest 证据与 855/969 可空列保持一致。
 */
class DorisWorkerOutputWriterAdapterMeituanMealTest {

    private static final String DIGEST = "a".repeat(64);
    private static final String TASK_ID = "task-meituan-meal-1";
    private static final String ATTEMPT_ID = "attempt-meituan-meal-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisMeituanMealWriter dorisWriter;
    private WorkerOutputRegistrationRepository registrations;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisMeituanMealWriter.class);
        registrations = mock(WorkerOutputRegistrationRepository.class);
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsMeituanMealOutputTypeWriter(dorisWriter, mapper)));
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
                {"output_type":"ODS_MEITUAN_MEAL_V1","rows":[{
                  "callback_type":"855","order_id":"9000000000000000007",
                  "source_app_id":"10001","poi_code":"2000007",
                  "food_done_status":"1","on_time_status":"2",
                  "not_on_time_reason_type":null,
                  "meal_updated_at":"2026-12-06T06:43:31Z",
                  "raw_source":null,"wm_order_id_view":null,
                  "source_event_at":"2026-12-06T06:43:32Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
    }

    private static OdsMeituanMealRow expectedRow() {
        return new OdsMeituanMealRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "855", "9000000000000000007", "10001", "2000007",
                "1", "2", null, "2026-12-06T06:43:31Z",
                null, null, "2026-12-06T06:43:32Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void persistsSingleAssessmentRowWithNullReasonAndCanonicalManifest() throws Exception {
        List<OdsMeituanMealRow> inserted = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(OdsMeituanMealRow.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanMealWriter.ReadResult.notFound())
                .thenReturn(DorisMeituanMealWriter.ReadResult.found(expectedRow()));

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        assertThat(inserted).hasSize(1);
        assertThat(inserted.getFirst().callbackType()).isEqualTo("855");
        assertThat(inserted.getFirst().foodDoneStatus()).isEqualTo("1");
        assertThat(inserted.getFirst().notOnTimeReasonType()).isNull();

        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_meituan_meal");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-meituan-meal");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-example-meituan-meal-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_meituan_meal/"
                        + TASK_ID + "/" + ATTEMPT_ID + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION);
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsMeituanMealRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedRow().canonicalBytes().length);
        assertThat(artifact.manifestDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void skipsInsertWhenTheSameClaimContentAlreadyExists() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisMeituanMealWriter.ReadResult.found(expectedRow()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        verify(dorisWriter, never()).write(any(OdsMeituanMealRow.class));
        assertThat(manifestPath).exists();
    }
}
