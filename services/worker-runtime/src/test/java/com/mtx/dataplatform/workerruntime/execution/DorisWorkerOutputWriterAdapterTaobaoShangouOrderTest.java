package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisTaobaoShangouOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsTaobaoShangouOrderOutputTypeWriter;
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
 * 验证淘宝 217 输出类型经适配器写入时，单行 Manifest 证据与可空 shop_id 保持一致。
 */
class DorisWorkerOutputWriterAdapterTaobaoShangouOrderTest {

    private static final String DIGEST = "a".repeat(64);
    private static final String TASK_ID = "task-taobao-shangou-1";
    private static final String ATTEMPT_ID = "attempt-taobao-shangou-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisTaobaoShangouOrderWriter dorisWriter;
    private WorkerOutputRegistrationRepository registrations;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisTaobaoShangouOrderWriter.class);
        registrations = mock(WorkerOutputRegistrationRepository.class);
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsTaobaoShangouOrderOutputTypeWriter(dorisWriter, mapper)));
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
                {"output_type":"ODS_TAOBAO_SHANGOU_ORDER_V1","rows":[{
                  "callback_type":"217","order_id":"8097180360010136914",
                  "source_app_id":"10001","shop_id":null,"request_id":"third-217",
                  "source_event_at":"1970-01-01T00:16:40Z",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
    }

    private static OdsTaobaoShangouOrderRow expectedRow() {
        return new OdsTaobaoShangouOrderRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "217", "8097180360010136914", "10001", null, "third-217",
                "1970-01-01T00:16:40Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void persistsSingleObservationRowWithNullShopAndCanonicalManifest() throws Exception {
        List<OdsTaobaoShangouOrderRow> inserted = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(OdsTaobaoShangouOrderRow.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisTaobaoShangouOrderWriter.ReadResult.notFound())
                .thenReturn(DorisTaobaoShangouOrderWriter.ReadResult.found(expectedRow()));

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        assertThat(inserted).hasSize(1);
        assertThat(inserted.getFirst().callbackType()).isEqualTo("217");
        assertThat(inserted.getFirst().orderId()).isEqualTo("8097180360010136914");
        assertThat(inserted.getFirst().shopId()).isNull();

        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_taobao_shangou_order");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-taobao-shangou-order");
        assertThat(member.path("storageProfileId").asText())
                .isEqualTo("doris-example-taobao-shangou-order-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_taobao_shangou_order/"
                        + TASK_ID + "/" + ATTEMPT_ID + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION);
        assertThat(member.path("schemaDigest").asText())
                .isEqualTo(OdsTaobaoShangouOrderRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedRow().canonicalBytes().length);
        assertThat(artifact.manifestDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void skipsInsertWhenTheSameClaimContentAlreadyExists() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisTaobaoShangouOrderWriter.ReadResult.found(expectedRow()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        verify(dorisWriter, never()).write(any(OdsTaobaoShangouOrderRow.class));
        assertThat(manifestPath).exists();
    }
}
