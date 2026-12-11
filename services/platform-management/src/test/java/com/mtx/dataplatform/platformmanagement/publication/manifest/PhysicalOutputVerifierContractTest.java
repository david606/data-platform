package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Physical Output Verifier SPI 契约测试。
 * 这些测试只验证通用契约，不伪装成真实物理存储集成测试。
 */
class PhysicalOutputVerifierContractTest {

    private static final OutputManifest.Member MEMBER = new OutputManifest.Member(
            "orders-part-0001",
            "orders",
            OutputManifest.ObjectKind.OBJECT,
            "localobject://task-1/attempt-1/7/3/objects/orders.parquet",
            "object-version-1",
            "a".repeat(64),
            "b".repeat(64),
            12L,
            4096L
    );

    @Test
    void shouldBindVerificationToImmutableExecutionAndManifestIdentity() {
        PhysicalOutputVerifier.VerificationRequest request =
                new PhysicalOutputVerifier.VerificationRequest(
                        "task-1", "attempt-1", 7, 3L, "manifest-1", "c".repeat(64), MEMBER
                );

        assertThat(request.taskId()).isEqualTo("task-1");
        assertThat(request.fencingToken()).isEqualTo(7);
        assertThat(request.claimGeneration()).isEqualTo(3L);
        assertThat(request.manifestDigest()).isEqualTo("c".repeat(64));
        assertThat(request.member()).isSameAs(MEMBER);
    }

    @Test
    void shouldRejectInvalidVerificationIdentityAndManifestDigest() {
        assertThatThrownBy(() -> new PhysicalOutputVerifier.VerificationRequest(
                "task-1", "attempt-1", 0, 3L, "manifest-1", "c".repeat(64), MEMBER
        )).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new PhysicalOutputVerifier.VerificationRequest(
                "task-1", "attempt-1", 7, 0L, "manifest-1", "c".repeat(64), MEMBER
        )).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new PhysicalOutputVerifier.VerificationRequest(
                "task-1", "attempt-1", 7, 3L, "manifest-1", "not-a-digest", MEMBER
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRepresentAllVerificationOutcomesWithoutCollapsingDependencyFailures() {
        assertThat(PhysicalOutputVerifier.VerificationResult.verified(
                "version-1", "a".repeat(64), "b".repeat(64), 12L, 4096L
        ).status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);

        assertThat(PhysicalOutputVerifier.VerificationResult.notFound("OBJECT_NOT_FOUND").status())
                .isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);

        assertThat(PhysicalOutputVerifier.VerificationResult.mismatch(
                "CONTENT_DIGEST_MISMATCH", "version-1", "a".repeat(64), "d".repeat(64), 12L, 4096L
        ).status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);

        assertThat(PhysicalOutputVerifier.VerificationResult.indeterminate("STORAGE_UNAVAILABLE").status())
                .isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
    }

    @Test
    void shouldRequireDiagnosticsForNonVerifiedResults() {
        assertThatThrownBy(() -> new PhysicalOutputVerifier.VerificationResult(
                PhysicalOutputVerifier.Status.NOT_FOUND, null, null, null, null, null, null
        )).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new PhysicalOutputVerifier.VerificationResult(
                PhysicalOutputVerifier.Status.VERIFIED, "UNEXPECTED_FAILURE", null, null, null, null, null
        )).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> PhysicalOutputVerifier.VerificationResult.verified(
                null, null, null, -1L, 10L
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
