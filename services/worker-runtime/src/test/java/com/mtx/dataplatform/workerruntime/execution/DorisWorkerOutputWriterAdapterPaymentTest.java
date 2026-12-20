package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsPaymentWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsPaymentOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证「新增输出类型」的端到端分派路径：同一适配器按 {@code output_type} 选择正确 Writer，
 * 且两类业务输出写入各自的物理表、各自的 Manifest 成员。
 *
 * <p>Mock 物理写入端口，不连接 Doris；Manifest 使用真实本地写入器，因此可以核验
 * objectKey / logicalObjectId / Storage Profile / Schema Digest 是否与输出类型声明一致。</p>
 */
class DorisWorkerOutputWriterAdapterPaymentTest {

    private static final String TASK_ID = "task-pay-1";
    private static final String ATTEMPT_ID = "attempt-pay-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;

    private static final String PAYMENT_OUTPUT = """
            {"output_type":"ODS_PAYMENT_OBSERVATION_POC_V1","rows":[{"order_id":"ORDER-PAY-1",
            "pay_type":"ONLINE","amount":"12.50","currency":"CNY",
            "input_ref":"ingestion-record/pay-1/raw-payload","input_version":"v1",
            "input_content_type":"application/json",
            "raw_payload_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]}
            """;

    @TempDir
    Path temporaryDirectory;

    @Test
    void dispatchesPaymentOutputToPaymentWriterAndWritesPaymentManifest() throws Exception {
        DorisWorkerOutputWriter legacyWriter = mock(DorisWorkerOutputWriter.class);
        DorisOdsPaymentWriter paymentWriter = mock(DorisOdsPaymentWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        OdsPaymentPocRow expected = expectedPaymentRow();
        when(paymentWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsPaymentWriter.ReadResult.notFound())
                .thenReturn(DorisOdsPaymentWriter.ReadResult.found(expected));

        DorisWorkerOutputWriterAdapter adapter = adapter(
                legacyWriter, paymentWriter, registrations);

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, PAYMENT_OUTPUT);

        verify(registrations).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, PAYMENT_OUTPUT);
        verify(paymentWriter).write(expected);
        // 支付输出不得落入旧版不透明输出路径。
        verify(legacyWriter, never()).write(eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN),
                eq(CLAIM_GENERATION), any());

        JsonNode member = readManifestMember();
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_payment_poc");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-payment-poc");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-ods-payment-poc-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_payment_poc/task-pay-1/attempt-pay-1/11/2");
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsPaymentPocRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expected.contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expected.canonicalBytes().length);
        assertThat(artifact.outputManifestRef()).startsWith("localmanifest://");
    }

    @Test
    void rejectsUnregisteredOutputTypeInsteadOfFallingBackToLegacyPath() throws Exception {
        DorisWorkerOutputWriter legacyWriter = mock(DorisWorkerOutputWriter.class);
        DorisOdsPaymentWriter paymentWriter = mock(DorisOdsPaymentWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);

        DorisWorkerOutputWriterAdapter adapter = adapter(legacyWriter, paymentWriter, registrations);
        String unknownType = """
                {"output_type":"ODS_UNKNOWN_POC_V1","rows":[{"order_id":"O"}]}
                """;

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, unknownType))
                .isInstanceOf(WorkerOutputTypeRegistry.UnsupportedOutputTypeException.class)
                .hasMessage("UNSUPPORTED_WORKER_OUTPUT_TYPE:ODS_UNKNOWN_POC_V1");

        // 未知类型不得产生任何物理写入或登记副作用。
        verify(paymentWriter, never()).write(any());
        verify(legacyWriter, never()).write(eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN),
                eq(CLAIM_GENERATION), any());
        verify(registrations, never()).register(any(), any(), any(Long.class), any(Long.class), any());
    }

    @Test
    void rejectsPaymentOutputThatViolatesItsOwnRowContractBeforeAnySideEffect() throws Exception {
        DorisWorkerOutputWriter legacyWriter = mock(DorisWorkerOutputWriter.class);
        DorisOdsPaymentWriter paymentWriter = mock(DorisOdsPaymentWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);

        DorisWorkerOutputWriterAdapter adapter = adapter(legacyWriter, paymentWriter, registrations);
        // 缺少 currency：解析必须在登记与写入之前失败。
        String invalid = """
                {"output_type":"ODS_PAYMENT_OBSERVATION_POC_V1","rows":[{"order_id":"O",
                "pay_type":"ONLINE","amount":"1.00",
                "input_ref":"r","input_version":"v1","input_content_type":"application/json",
                "raw_payload_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]}
                """;

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("ODS_PAYMENT_OUTPUT_ROW_SCHEMA_INVALID");

        verify(registrations, never()).register(any(), any(), any(Long.class), any(Long.class), any());
        verify(paymentWriter, never()).write(any());
    }

    @Test
    void rejectsRetryWithDifferentPaymentContentForSameClaimIdentity() throws Exception {
        DorisWorkerOutputWriter legacyWriter = mock(DorisWorkerOutputWriter.class);
        DorisOdsPaymentWriter paymentWriter = mock(DorisOdsPaymentWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        // 已存在不同金额的行 → 同一 Claim 身份的内容冲突必须被拒绝。
        OdsPaymentPocRow conflicting = new OdsPaymentPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "ORDER-PAY-1", "ONLINE", "99.99", "CNY",
                "ingestion-record/pay-1/raw-payload", "v1", "application/json", "a".repeat(64));
        when(paymentWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsPaymentWriter.ReadResult.found(conflicting));

        DorisWorkerOutputWriterAdapter adapter = adapter(legacyWriter, paymentWriter, registrations);

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, PAYMENT_OUTPUT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);

        verify(paymentWriter, never()).write(any());
        verify(registrations, never()).register(any(), any(), any(Long.class), any(Long.class), any());
    }

    private DorisWorkerOutputWriterAdapter adapter(
            DorisWorkerOutputWriter legacyWriter,
            DorisOdsPaymentWriter paymentWriter,
            WorkerOutputRegistrationRepository registrations
    ) throws Exception {
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsPaymentOutputTypeWriter(paymentWriter, new ObjectMapper()),
                new OdsOrderOutputTypeWriter(mock(DorisOdsOrderWriter.class), new ObjectMapper())));
        // 必须使用 realPath：macOS 的临时目录经 /private 符号链接解析，
        // 写入器会拒绝不在配置根目录真实路径内的目标。
        Path root = temporaryDirectory.toRealPath();
        return new DorisWorkerOutputWriterAdapter(
                legacyWriter, registry, registrations,
                new LocalWorkerManifestWriter(root, new ObjectMapper()),
                new ObjectMapper());
    }

    private JsonNode readManifestMember() throws Exception {
        Path manifest = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
        return new ObjectMapper().readTree(Files.readAllBytes(manifest)).path("members").get(0);
    }

    private static OdsPaymentPocRow expectedPaymentRow() {
        return new OdsPaymentPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "ORDER-PAY-1", "ONLINE", "12.50", "CNY",
                "ingestion-record/pay-1/raw-payload", "v1", "application/json", "a".repeat(64));
    }
}
