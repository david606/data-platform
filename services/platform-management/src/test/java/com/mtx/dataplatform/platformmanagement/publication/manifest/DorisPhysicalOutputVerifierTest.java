package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DorisPhysicalOutputVerifierTest {

    private static final String TASK_ID = "task-1";
    private static final String ATTEMPT_ID = "attempt-1";
    private static final long FENCING_TOKEN = 7L;
    private static final long CLAIM_GENERATION = 3L;
    private static final String LOCATOR =
            "doris://data_platform_poc/poc_events/task-1/attempt-1/7/3";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DorisPhysicalOutputVerifier verifier = DorisVerifierTestFactory.create(jdbc);

    @Test
    void verifiesWhenTheRowMatchesDeclaredContentMetadata() {
        String content = "中文";
        query().thenReturn(List.of(content));

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request(content, null));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedContentDigest()).isEqualTo(sha256(content));
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + sha256(content));
        assertThat(result.observedByteSize()).isEqualTo((long) content.getBytes(StandardCharsets.UTF_8).length);
        assertThat(result.observedRowCount()).isNull();
        verify(jdbc).query(
                eq(LegacyPocEventVerificationPlugin.SELECT_SQL),
                anyRowMapper(),
                eq(TASK_ID),
                eq(ATTEMPT_ID),
                eq(FENCING_TOKEN),
                eq(CLAIM_GENERATION)
        );
    }

    @Test
    void returnsNotFoundWhenTheFullIdentityHasNoRow() {
        query().thenReturn(List.of());

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request("missing", null));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_OBJECT_NOT_FOUND");
    }

    @Test
    void returnsMismatchWhenContentDigestDiffers() {
        String content = "{\"b\":2}";
        query().thenReturn(List.of(content));
        PhysicalOutputVerifier.VerificationRequest request = request(content, null, "b".repeat(64), null);

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request);

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("CONTENT_DIGEST_MISMATCH");
        assertThat(result.observedContentDigest()).isEqualTo(sha256(content));
    }

    @Test
    void returnsMismatchWhenUtf8ByteSizeDiffers() {
        String content = "中文";
        query().thenReturn(List.of(content));
        PhysicalOutputVerifier.VerificationRequest request = request(content, 1L);

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request);

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("BYTE_SIZE_MISMATCH");
        assertThat(result.observedByteSize()).isEqualTo(6L);
    }

    @Test
    void returnsMismatchWhenPhysicalObjectVersionDiffers() {
        String content = "same-bytes";
        query().thenReturn(List.of(content));
        OutputManifest.Member member = member(content, null, sha256(content), "sha256:" + "c".repeat(64));

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request(member));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("PHYSICAL_OBJECT_VERSION_MISMATCH");
    }

    @Test
    void doesNotTreatDeclaredRowCountAsVerified() {
        String content = "rows";
        query().thenReturn(List.of(content));
        OutputManifest.Member member = new OutputManifest.Member(
                "output.json", "worker-output", OutputManifest.ObjectKind.OBJECT,
                LOCATOR, "sha256:" + sha256(content), schemaDigest(), sha256(content),
                25L, (long) content.getBytes(StandardCharsets.UTF_8).length
        );

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request(member));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode()).isEqualTo("ROW_COUNT_NOT_AVAILABLE_FOR_DORIS_ROW");
        assertThat(result.observedRowCount()).isNull();
    }

    @Test
    void returnsIndeterminateWhenTheQueryFails() {
        query().thenThrow(new DataRetrievalFailureException("doris unavailable"));

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request("unused", null));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_QUERY_FAILED");
    }

    @Test
    void doesNotQueryWhenLocatorIdentityDiffersFromTheAttempt() {
        PhysicalOutputVerifier.VerificationRequest request = new PhysicalOutputVerifier.VerificationRequest(
                "other-task", ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-1", "a".repeat(64), member("content", null, sha256("content"), null)
        );

        PhysicalOutputVerifier.VerificationResult result = verifier.verify(request);

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("EXECUTION_IDENTITY_MISMATCH");
        verify(jdbc, never()).query(anyString(), anyRowMapper(), any(), any(), any(), any());
    }

    @Test
    void rejectsLocatorThatOnlySharesTheDorisPrefix() {
        Set<String> allowed = DorisVerifierTestFactory.registry(jdbc).allowedLocatorTables();
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                "doris://data_platform_poc", allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION
        )).isFalse();
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, "other-task", ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION
        )).isFalse();
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, null
        )).isFalse();
        assertThat(DorisPhysicalLocators.allowedForAttempt(
                LOCATOR, allowed, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION
        )).isTrue();
    }

    @SuppressWarnings("unchecked")
    private org.mockito.stubbing.OngoingStubbing<List<String>> query() {
        return when(jdbc.query(
                eq(LegacyPocEventVerificationPlugin.SELECT_SQL),
                any(RowMapper.class),
                eq(TASK_ID),
                eq(ATTEMPT_ID),
                eq(FENCING_TOKEN),
                eq(CLAIM_GENERATION)
        ));
    }

    private static PhysicalOutputVerifier.VerificationRequest request(String content, Long byteSize) {
        return request(content, byteSize, sha256(content), null);
    }

    private static PhysicalOutputVerifier.VerificationRequest request(
            String content, Long byteSize, String contentDigest, String objectVersion
    ) {
        return request(member(content, byteSize, contentDigest, objectVersion));
    }

    private static PhysicalOutputVerifier.VerificationRequest request(OutputManifest.Member member) {
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-1", "a".repeat(64), member
        );
    }

    private static OutputManifest.Member member(
            String content, Long byteSize, String contentDigest, String objectVersion
    ) {
        long size = byteSize == null ? content.getBytes(StandardCharsets.UTF_8).length : byteSize;
        return new OutputManifest.Member(
                "output.json",
                "worker-output",
                OutputManifest.ObjectKind.OBJECT,
                LOCATOR,
                objectVersion == null ? "sha256:" + sha256(content) : objectVersion,
                schemaDigest(),
                contentDigest,
                null,
                size
        );
    }

    private static String schemaDigest() {
        return sha256("worker-runtime-simulation-output/v1");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<String> anyRowMapper() {
        return any(RowMapper.class);
    }
}
