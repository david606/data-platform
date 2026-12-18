package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessResourceFailureException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DorisWorkerOutputWriterAdapterOdsOrderTest {

    private static final String TASK_ID = "task-1";
    private static final String ATTEMPT_ID = "attempt-1";
    private static final long FENCING_TOKEN = 7L;
    private static final long CLAIM_GENERATION = 3L;
    private static final String OUTPUT = """
            {"output_type":"ODS_ORDER_POC_V1","rows":[{"order_id":"ORDER-1",
            "input_ref":"ingestion/record-1","input_version":"v1",
            "input_content_type":"application/json","raw_payload_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]}
            """;

    @TempDir
    Path temporaryDirectory;

    @Test
    void persistsOdsRowAndWritesManifestOnlyAfterReadBackConfirmation() throws Exception {
        DorisWorkerOutputWriter legacyWriter = mock(DorisWorkerOutputWriter.class);
        DorisOdsOrderWriter odsWriter = mock(DorisOdsOrderWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        OdsOrderPocRow row = expectedRow();
        when(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsOrderWriter.ReadResult.notFound())
                .thenReturn(DorisOdsOrderWriter.ReadResult.found(row));

        LocalWorkerManifestWriter manifestWriter =
                new LocalWorkerManifestWriter(temporaryDirectory, new ObjectMapper());
        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                legacyWriter, odsWriter, registrations, manifestWriter, new ObjectMapper());

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);

        verify(registrations).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);
        verify(odsWriter).write(row);
        verify(legacyWriter, never()).write(eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION), eq(OUTPUT));

        Path manifestPath = manifestWriter.attemptDirectory(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION).resolve("manifest.json");
        JsonNode manifest = new ObjectMapper().readTree(Files.readAllBytes(manifestPath));
        JsonNode member = manifest.path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_order_poc");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-order-poc");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/3");
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsOrderPocRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(row.contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(row.canonicalBytes().length);
        assertThat(artifact.outputManifestRef()).startsWith("localmanifest://");
        assertThat(artifact.resultDigest()).isEqualTo(LocalWorkerOutputWriter.workerResultDigest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                LocalWorkerOutputWriter.sha256Hex(OUTPUT.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }

    @Test
    void confirmsAnAmbiguousInsertFailureByReadingTheExactSameOdsRow() {
        DorisOdsOrderWriter odsWriter = mock(DorisOdsOrderWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        OdsOrderPocRow row = expectedRow();
        when(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsOrderWriter.ReadResult.notFound())
                .thenReturn(DorisOdsOrderWriter.ReadResult.found(row));
        doThrow(new DataAccessResourceFailureException("simulated insert timeout"))
                .when(odsWriter).write(row);

        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class), odsWriter, registrations,
                new LocalWorkerManifestWriter(temporaryDirectory, new ObjectMapper()), new ObjectMapper());

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);

        assertThat(artifact.outputManifestRef()).startsWith("localmanifest://");
        verify(odsWriter).write(row);
    }

    @Test
    void rejectsDifferentExistingPhysicalContentBeforeRegistrationOrManifest() {
        DorisOdsOrderWriter odsWriter = mock(DorisOdsOrderWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        OdsOrderPocRow different = new OdsOrderPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, "ORDER-OTHER",
                "ingestion/record-1", "v1", "application/json", "a".repeat(64));
        when(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsOrderWriter.ReadResult.found(different));

        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class), odsWriter, registrations,
                new LocalWorkerManifestWriter(temporaryDirectory, new ObjectMapper()), new ObjectMapper());

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        verify(registrations, never()).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);
        verify(odsWriter, never()).write(eq(expectedRow()));
    }


    @Test
    void doesNotWriteManifestWhenInsertFailsAndReadBackFindsNoRow() throws Exception {
        DorisOdsOrderWriter odsWriter = mock(DorisOdsOrderWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        OdsOrderPocRow row = expectedRow();
        DataAccessResourceFailureException insertFailure =
                new DataAccessResourceFailureException("simulated Doris insert failure");
        when(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsOrderWriter.ReadResult.notFound())
                .thenReturn(DorisOdsOrderWriter.ReadResult.notFound());
        doThrow(insertFailure).when(odsWriter).write(row);

        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class), odsWriter, registrations,
                new LocalWorkerManifestWriter(temporaryDirectory, new ObjectMapper()), new ObjectMapper());

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT))
                .isSameAs(insertFailure);
        assertThat(Files.exists(temporaryDirectory.resolve(TASK_ID))).isFalse();
    }


    @Test
    void retriesAnAlreadyConfirmedSameRowWithoutIssuingAnotherInsert() {
        DorisOdsOrderWriter odsWriter = mock(DorisOdsOrderWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        OdsOrderPocRow row = expectedRow();
        when(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisOdsOrderWriter.ReadResult.found(row));

        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class), odsWriter, registrations,
                new LocalWorkerManifestWriter(temporaryDirectory, new ObjectMapper()), new ObjectMapper());

        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);

        assertThat(artifact.outputManifestRef()).startsWith("localmanifest://");
        verify(odsWriter, never()).write(eq(row));
        verify(registrations).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);
    }

    @Test
    void doesNotWriteManifestWhenDorisReadBackIsAmbiguous() {
        DorisOdsOrderWriter odsWriter = mock(DorisOdsOrderWriter.class);
        WorkerOutputRegistrationRepository registrations = mock(WorkerOutputRegistrationRepository.class);
        when(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenThrow(new DorisOdsOrderWriter.AmbiguousOdsOrderException());

        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class), odsWriter, registrations,
                new LocalWorkerManifestWriter(temporaryDirectory, new ObjectMapper()), new ObjectMapper());

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT))
                .isInstanceOf(DorisOdsOrderWriter.AmbiguousOdsOrderException.class);
        verify(registrations, never()).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);
        verify(odsWriter, never()).write(eq(expectedRow()));
        assertThat(Files.exists(temporaryDirectory.resolve(TASK_ID))).isFalse();
    }


    /**
     * 与生产 LocalWorkerOutputWriter 一致，Manifest 根目录使用真实路径。
     * JUnit 临时目录在部分 macOS 环境下可能经过 /var -> /private/var 符号链接；
     * ensureDirectory 会校验 real path，测试夹具也必须传入 canonical root。
     */
    private LocalWorkerManifestWriter newManifestWriter() {
        try {
            return new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), new ObjectMapper());
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot resolve test output root", exception);
        }
    }

    private static OdsOrderPocRow expectedRow() {
        return new OdsOrderPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, "ORDER-1",
                "ingestion/record-1", "v1", "application/json", "a".repeat(64));
    }
}
