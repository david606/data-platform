package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisDwdFuiouPaymentSourceWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DwdFuiouPaymentSourceOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 同一 Claim 重复写入支付来源事实时，走现有任务幂等契约：内容相同则跳过 INSERT。
 */
class DorisWorkerOutputWriterAdapterFuiouPaymentSourceFactTest {

    private static final String TASK_ID = "task-pay-fact-1";
    private static final String ATTEMPT_ID = "attempt-pay-fact-1";
    private static final long FENCING_TOKEN = 1L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String INPUT_VERSION = "version-7691394d3d8c9c01804a3abe75d949bf";
    private static final String DIGEST = "a".repeat(64);

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisDwdFuiouPaymentSourceWriter dorisWriter;
    private WorkerOutputRegistrationRepository registrations;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisDwdFuiouPaymentSourceWriter.class);
        registrations = mock(WorkerOutputRegistrationRepository.class);
        adapter = new DorisWorkerOutputWriterAdapter(
                mock(com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter.class),
                new WorkerOutputTypeRegistry(List.of(
                        new DwdFuiouPaymentSourceOutputTypeWriter(dorisWriter, mapper))),
                registrations,
                new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), mapper),
                mapper);
        manifestPath = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
    }

    @Test
    void skipsSecondInsertWhenTheSameClaimAndContentAlreadyExist() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisDwdFuiouPaymentSourceWriter.ReadResult.notFound())
                .thenReturn(DorisDwdFuiouPaymentSourceWriter.ReadResult.found(expectedRow()))
                .thenReturn(DorisDwdFuiouPaymentSourceWriter.ReadResult.found(expectedRow()));

        WorkerOutputWriter.OutputArtifact first = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, paymentFactOutput());
        WorkerOutputWriter.OutputArtifact second = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, paymentFactOutput());

        verify(dorisWriter, times(1)).write(expectedRow());
        assertThat(second.resultDigest()).isEqualTo(first.resultDigest());
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo(DwdFuiouPaymentSourceRow.TABLE_NAME);
        assertThat(member.path("rowCount").asLong()).isEqualTo(1L);
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
    }

    @Test
    void rejectsDifferentPaymentFactContentForTheSameClaim() {
        DwdFuiouPaymentSourceRow conflicting = new DwdFuiouPaymentSourceRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "E2E20261229PAY001", "2026-01-01 12:00:00", "REDACTED_MCHNT", "1",
                "true", "9999", "0", DwdFuiouPaymentSourceRow.ORDER_ASSOCIATION_KIND,
                "ods-row://ods_fuiou_payment_push/" + TASK_ID, INPUT_VERSION, DIGEST);
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisDwdFuiouPaymentSourceWriter.ReadResult.found(conflicting));

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, paymentFactOutput()))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        verify(dorisWriter, never()).write(any());
        verify(registrations, never()).register(any(), any(), any(Long.class), any(Long.class), any());
    }

    private static String paymentFactOutput() {
        return """
                {"output_type":"DWD_FUIOU_PAYMENT_SOURCE_V1","rows":[{
                  "pay_ssn":"E2E20261229PAY001","pay_tm":"2026-01-01 12:00:00","mchnt_cd":"REDACTED_MCHNT",
                  "pay_state":"1","fy_settle":"true","pay_amt":"1500","order_no":"0",
                  "order_association_kind":"WEAK_ORDER_NO",
                  "source_input_ref":"ods-row://ods_fuiou_payment_push/%s",
                  "source_input_version":"%s","source_raw_payload_sha256":"%s"}]}
                """.formatted(TASK_ID, INPUT_VERSION, DIGEST);
    }

    private static DwdFuiouPaymentSourceRow expectedRow() {
        return new DwdFuiouPaymentSourceRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "E2E20261229PAY001", "2026-01-01 12:00:00", "REDACTED_MCHNT", "1",
                "true", "1500", "0", DwdFuiouPaymentSourceRow.ORDER_ASSOCIATION_KIND,
                "ods-row://ods_fuiou_payment_push/" + TASK_ID, INPUT_VERSION, DIGEST);
    }
}
