package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisTaobaoOrderDetailQueryWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsTaobaoOrderDetailQueryOutputTypeWriter;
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

class DorisWorkerOutputWriterAdapterTaobaoOrderDetailQueryTest {

    private static final String DIGEST = "a".repeat(64);
    private static final String TASK_ID = "task-taobao-query-1";
    private static final String ATTEMPT_ID = "attempt-taobao-query-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;
    private static final String RESPONSE = "{\"id\":\"8097180360010136914\"}";

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisTaobaoOrderDetailQueryWriter dorisWriter;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisTaobaoOrderDetailQueryWriter.class);
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsTaobaoOrderDetailQueryOutputTypeWriter(dorisWriter, mapper)));
        adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class),
                registry,
                mock(WorkerOutputRegistrationRepository.class),
                new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), mapper),
                mapper);
        manifestPath = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
    }

    private static String output() {
        return """
                {"output_type":"ODS_TAOBAO_ORDER_DETAIL_QUERY_V1","rows":[{
                  "order_id":"8097180360010136914",
                  "trigger_source_event_id":"8097180360010136914:217:1000",
                  "trigger_request_id":"third-217","source_app_id":"10001",
                  "query_action":"getOrder","queried_at":"2026-12-29T06:00:00Z",
                  "query_http_status":"200","query_response_json":%s,
                  "query_response_sha256":"%s",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(new ObjectMapper().valueToTree(RESPONSE).toString(), DIGEST, DIGEST);
    }

    private static OdsTaobaoOrderDetailQueryRow expectedRow() {
        return new OdsTaobaoOrderDetailQueryRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "8097180360010136914", "8097180360010136914:217:1000", "third-217", "10001",
                "getOrder", "2026-12-29T06:00:00Z", "200", RESPONSE, DIGEST,
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void persistsQueryRowAndCanonicalManifest() throws Exception {
        List<OdsTaobaoOrderDetailQueryRow> inserted = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(OdsTaobaoOrderDetailQueryRow.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisTaobaoOrderDetailQueryWriter.ReadResult.notFound())
                .thenReturn(DorisTaobaoOrderDetailQueryWriter.ReadResult.found(expectedRow()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());

        assertThat(inserted).hasSize(1);
        assertThat(inserted.getFirst().orderId()).isEqualTo("8097180360010136914");
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_taobao_order_detail_query");
        assertThat(member.path("storageProfileId").asText())
                .isEqualTo("doris-example-taobao-order-detail-query-v1");
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
    }

    @Test
    void skipsInsertWhenSameClaimAlreadyExists() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisTaobaoOrderDetailQueryWriter.ReadResult.found(expectedRow()));
        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output());
        verify(dorisWriter, never()).write(any(OdsTaobaoOrderDetailQueryRow.class));
    }
}
