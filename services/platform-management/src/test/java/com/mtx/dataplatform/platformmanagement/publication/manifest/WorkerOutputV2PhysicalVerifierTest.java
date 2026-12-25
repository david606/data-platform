package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Worker Output v2 物理验证：Local File 与 Doris 适配器共用同一内容契约。
 * 只使用临时目录与 Mockito，不访问真实数据库或存储。
 */
class WorkerOutputV2PhysicalVerifierTest {

    private static final String V2_SCHEMA = PocReadModel.workerOutputSchemaDigestV2();
    private static final String LOCAL_LOCATOR = "localobject://task-1/attempt-1/7/3/objects/worker-output.json";
    private static final String DORIS_LOCATOR = "doris://data_platform_poc/poc_events/task-1/attempt-1/7/3";
    private static final String VALID = "{\"rows\":[{\"order_id\":\"A-1\"},{\"order_id\":\"A-2\",\"extra\":1}]}";

    @TempDir
    Path root;

    // ---------------- Local File ----------------

    @Test
    void localVerifiesValidContentUnknownFieldsAndEmptyRows() throws Exception {
        LocalFilePhysicalOutputVerifier verifier = new LocalFilePhysicalOutputVerifier(root.toString());

        write(VALID.getBytes(StandardCharsets.UTF_8));
        var ok = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, VALID.getBytes(StandardCharsets.UTF_8), 2L));
        assertThat(ok.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(ok.observedRowCount()).isEqualTo(2L);
        assertThat(ok.observedSchemaDigest()).isEqualTo(V2_SCHEMA);

        byte[] empty = "{\"rows\":[]}".getBytes(StandardCharsets.UTF_8);
        write(empty);
        var emptyRows = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, empty, 0L));
        assertThat(emptyRows.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(emptyRows.observedRowCount()).isZero();
    }

    @Test
    void localMapsDeterministicContentViolationsToMismatchWithStableCodes() throws Exception {
        LocalFilePhysicalOutputVerifier verifier = new LocalFilePhysicalOutputVerifier(root.toString());
        assertLocalMismatch(verifier, "not json".getBytes(StandardCharsets.UTF_8), "WORKER_OUTPUT_JSON_INVALID");
        assertLocalMismatch(verifier, "[]".getBytes(StandardCharsets.UTF_8), "WORKER_OUTPUT_ROOT_INVALID");
        assertLocalMismatch(verifier, "{}".getBytes(StandardCharsets.UTF_8), "WORKER_OUTPUT_ROWS_REQUIRED");
        assertLocalMismatch(verifier, "{\"rows\":[1]}".getBytes(StandardCharsets.UTF_8), "WORKER_OUTPUT_ROW_INVALID");
        assertLocalMismatch(verifier, "{\"rows\":[{}]}".getBytes(StandardCharsets.UTF_8),
                "WORKER_OUTPUT_ORDER_ID_MISSING");
        assertLocalMismatch(verifier, "{\"rows\":[{\"order_id\":null}]}".getBytes(StandardCharsets.UTF_8),
                "WORKER_OUTPUT_ORDER_ID_NULL");
        assertLocalMismatch(verifier, "{\"rows\":[{\"order_id\":7}]}".getBytes(StandardCharsets.UTF_8),
                "WORKER_OUTPUT_ORDER_ID_TYPE_INVALID");
        assertLocalMismatch(verifier, "{\"rows\":[{\"order_id\":\"  \"}]}".getBytes(StandardCharsets.UTF_8),
                "WORKER_OUTPUT_ORDER_ID_BLANK");
        assertLocalMismatch(verifier, new byte[] {'{', '"', 'r', (byte) 0xC3, (byte) 0x28, '}'},
                "WORKER_OUTPUT_UTF8_INVALID");
        byte[] bom = ("\uFEFF" + VALID).getBytes(StandardCharsets.UTF_8);
        assertLocalMismatch(verifier, bom, "WORKER_OUTPUT_JSON_INVALID");
    }

    @Test
    void localRejectsRowCountMismatchMissingRowCountAndTheV1SchemaDigest() throws Exception {
        LocalFilePhysicalOutputVerifier verifier = new LocalFilePhysicalOutputVerifier(root.toString());
        byte[] content = VALID.getBytes(StandardCharsets.UTF_8);
        write(content);

        var wrongCount = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, content, 1L));
        assertThat(wrongCount.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(wrongCount.diagnosticCode()).isEqualTo("ROW_COUNT_MISMATCH");

        var noCount = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, content, null));
        assertThat(noCount.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(noCount.diagnosticCode()).isEqualTo("ROW_COUNT_REQUIRED");

        var v1Schema = verifier.verifyWorkerOutputV2(request(
                LOCAL_LOCATOR, content, 2L, legacySchemaDigest(), sha256(content), (long) content.length));
        assertThat(v1Schema.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(v1Schema.diagnosticCode()).isEqualTo("SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH");
    }

    @Test
    void localChecksIntegrityEvidenceBeforeContentAndSeparatesStorageFailures() throws Exception {
        LocalFilePhysicalOutputVerifier verifier = new LocalFilePhysicalOutputVerifier(root.toString());
        byte[] content = VALID.getBytes(StandardCharsets.UTF_8);
        write(content);

        var badDigest = verifier.verifyWorkerOutputV2(request(
                LOCAL_LOCATOR, content, 2L, V2_SCHEMA, "f".repeat(64), (long) content.length));
        assertThat(badDigest.diagnosticCode()).isEqualTo("CONTENT_DIGEST_MISMATCH");
        var badSize = verifier.verifyWorkerOutputV2(request(
                LOCAL_LOCATOR, content, 2L, V2_SCHEMA, sha256(content), 1L));
        assertThat(badSize.diagnosticCode()).isEqualTo("BYTE_SIZE_MISMATCH");

        Files.delete(objectPath());
        var missing = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, content, 2L));
        assertThat(missing.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);

        Files.createDirectories(objectPath());
        var notRegular = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, content, 2L));
        assertThat(notRegular.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
    }

    @Test
    void localV1VerificationOfHistoricalOpaqueOutputIsUnchanged() throws Exception {
        LocalFilePhysicalOutputVerifier verifier = new LocalFilePhysicalOutputVerifier(root.toString());
        byte[] opaque = "opaque-v1-output".getBytes(StandardCharsets.UTF_8);
        write(opaque);

        var result = verifier.verify(request(
                LOCAL_LOCATOR, opaque, null, legacySchemaDigest(), sha256(opaque), (long) opaque.length));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedRowCount()).isNull();
    }

    // ---------------- Doris ----------------

    @Test
    void dorisVerifiesValidContentAndRowCountThroughTheSharedContract() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        query(jdbc).thenReturn(List.of(VALID));
        DorisPhysicalOutputVerifier verifier = DorisVerifierTestFactory.create(jdbc);

        var ok = verifier.verifyWorkerOutputV2(request(DORIS_LOCATOR, VALID.getBytes(StandardCharsets.UTF_8), 2L));

        assertThat(ok.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(ok.observedRowCount()).isEqualTo(2L);
    }

    @Test
    void dorisMapsContentViolationsAndRowCountDriftToMismatchAndQueryFailureToIndeterminate() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DorisPhysicalOutputVerifier verifier = DorisVerifierTestFactory.create(jdbc);

        String blank = "{\"rows\":[{\"order_id\":\" \"}]}";
        query(jdbc).thenReturn(List.of(blank));
        var blankResult = verifier.verifyWorkerOutputV2(
                request(DORIS_LOCATOR, blank.getBytes(StandardCharsets.UTF_8), 1L));
        assertThat(blankResult.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(blankResult.diagnosticCode()).isEqualTo("WORKER_OUTPUT_ORDER_ID_BLANK");

        String opaque = "opaque";
        query(jdbc).thenReturn(List.of(opaque));
        var opaqueResult = verifier.verifyWorkerOutputV2(
                request(DORIS_LOCATOR, opaque.getBytes(StandardCharsets.UTF_8), 0L));
        assertThat(opaqueResult.diagnosticCode()).isEqualTo("WORKER_OUTPUT_JSON_INVALID");

        query(jdbc).thenReturn(List.of(VALID));
        var drift = verifier.verifyWorkerOutputV2(
                request(DORIS_LOCATOR, VALID.getBytes(StandardCharsets.UTF_8), 5L));
        assertThat(drift.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(drift.diagnosticCode()).isEqualTo("ROW_COUNT_MISMATCH");

        query(jdbc).thenThrow(new DataRetrievalFailureException("doris unavailable"));
        var unavailable = verifier.verifyWorkerOutputV2(
                request(DORIS_LOCATOR, VALID.getBytes(StandardCharsets.UTF_8), 2L));
        assertThat(unavailable.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(unavailable.diagnosticCode()).isEqualTo("DORIS_QUERY_FAILED");

        query(jdbc).thenReturn(List.of());
        var missing = verifier.verifyWorkerOutputV2(
                request(DORIS_LOCATOR, VALID.getBytes(StandardCharsets.UTF_8), 2L));
        assertThat(missing.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
    }

    @Test
    void dorisV2RejectsTheOdsLocatorWithoutQueryingAndV1KeepsOpaqueSemantics() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DorisPhysicalOutputVerifier verifier = DorisVerifierTestFactory.create(jdbc);
        byte[] content = VALID.getBytes(StandardCharsets.UTF_8);

        var ods = verifier.verifyWorkerOutputV2(request(
                "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/3", content, 2L));
        assertThat(ods.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(ods.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED");
        verify(jdbc, never()).query(any(String.class), anyMapper(), any(), any(), any(), any());

        byte[] opaque = "opaque".getBytes(StandardCharsets.UTF_8);
        query(jdbc).thenReturn(List.of("opaque"));
        var v1 = verifier.verify(request(
                DORIS_LOCATOR, opaque, null, legacySchemaDigest(), sha256(opaque), (long) opaque.length));
        assertThat(v1.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
    }

    // ---------------- Routing / SPI default ----------------

    @Test
    void routingSendsV2VerificationToTheMatchingAdapterOnly() {
        LocalFilePhysicalOutputVerifier local = mock(LocalFilePhysicalOutputVerifier.class);
        DorisPhysicalOutputVerifier doris = mock(DorisPhysicalOutputVerifier.class);
        when(local.verifyWorkerOutputV2(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.notFound("LOCAL_V2"));
        when(doris.verifyWorkerOutputV2(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.notFound("DORIS_V2"));
        RoutingPhysicalOutputVerifier router = new RoutingPhysicalOutputVerifier(local, doris);
        byte[] content = VALID.getBytes(StandardCharsets.UTF_8);

        assertThat(router.verifyWorkerOutputV2(request(LOCAL_LOCATOR, content, 2L)).diagnosticCode())
                .isEqualTo("LOCAL_V2");
        assertThat(router.verifyWorkerOutputV2(request(DORIS_LOCATOR, content, 2L)).diagnosticCode())
                .isEqualTo("DORIS_V2");
        verify(local, never()).verify(any());
        verify(doris, never()).verify(any());
        assertThat(router.verifyWorkerOutputV2(request("s3://bucket/object", content, 2L)).diagnosticCode())
                .isEqualTo("PHYSICAL_LOCATOR_INVALID");
    }

    @Test
    void verifiersWithoutV2SupportFailClosed() {
        PhysicalOutputVerifier legacyOnly = request -> PhysicalOutputVerifier.VerificationResult.verified(
                null, null, null, null, null);

        var result = legacyOnly.verifyWorkerOutputV2(request(
                LOCAL_LOCATOR, VALID.getBytes(StandardCharsets.UTF_8), 2L));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_V2_VERIFICATION_UNSUPPORTED");
    }

    // ---------------- helpers ----------------

    private void assertLocalMismatch(LocalFilePhysicalOutputVerifier verifier, byte[] content, String code)
            throws Exception {
        write(content);
        var result = verifier.verifyWorkerOutputV2(request(LOCAL_LOCATOR, content, 1L));
        assertThat(result.status()).as(code).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo(code);
    }

    private Path objectPath() {
        return root.resolve("task-1/attempt-1/7/3/objects/worker-output.json");
    }

    private void write(byte[] content) throws Exception {
        Path file = objectPath();
        if (Files.isDirectory(file)) Files.delete(file);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }

    private static PhysicalOutputVerifier.VerificationRequest request(String locator, byte[] content, Long rowCount) {
        return request(locator, content, rowCount, V2_SCHEMA, sha256(content), (long) content.length);
    }

    private static PhysicalOutputVerifier.VerificationRequest request(
            String locator, byte[] content, Long rowCount, String schemaDigest, String contentDigest, Long byteSize
    ) {
        OutputManifest.Member member = new OutputManifest.Member(
                "worker-output.json", "worker-output", OutputManifest.ObjectKind.OBJECT, locator,
                "sha256:" + sha256(content), schemaDigest, contentDigest, rowCount, byteSize);
        return new PhysicalOutputVerifier.VerificationRequest(
                "task-1", "attempt-1", 7L, 3L, "manifest-1", "a".repeat(64), member);
    }

    @SuppressWarnings("unchecked")
    private static org.mockito.stubbing.OngoingStubbing<List<String>> query(JdbcTemplate jdbc) {
        return when(jdbc.query(
                eq(LegacyPocEventVerificationPlugin.SELECT_SQL), any(RowMapper.class),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L)));
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<String> anyMapper() {
        return any(RowMapper.class);
    }

    private static String legacySchemaDigest() {
        return sha256("worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
