package com.mtx.dataplatform.platformmanagement.publication.validation;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.DorisPhysicalOutputVerifier;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifest;
import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifier;
import org.junit.jupiter.api.Test;
import java.sql.SQLException;
import javax.sql.DataSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 物理输出完整性规则的状态映射与执行身份绑定测试。 */
class PhysicalOutputIntegrityValidationRuleTest {

    @Test
    void shouldPassOnlyWhenEveryManifestMemberIsVerified() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        when(verifier.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.verified(
                        "sha256:" + "b".repeat(64), "c".repeat(64), "b".repeat(64), null, 12L
                )
        );
        PhysicalOutputIntegrityValidationRule rule = new PhysicalOutputIntegrityValidationRule(verifier);

        ValidationRuleResult result = rule.evaluate(context());

        assertThat(result.result()).isEqualTo("PASSED");
        assertThat(result.evaluatedCount()).isEqualTo(1L);
        assertThat(result.failedCount()).isZero();
        verify(verifier).verify(any(PhysicalOutputVerifier.VerificationRequest.class));
    }

    @Test
    void shouldMapMissingOrMismatchedObjectsToFailed() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        when(verifier.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.notFound("PHYSICAL_OBJECT_NOT_FOUND")
        );

        ValidationRuleResult result = new PhysicalOutputIntegrityValidationRule(verifier).evaluate(context());

        assertThat(result.result()).isEqualTo("FAILED");
        assertThat(result.failedCount()).isEqualTo(1L);
        assertThat(result.diagnosticCode()).isEqualTo("PHYSICAL_OBJECT_NOT_FOUND");
        assertThat(result.diagnosticRef()).isEqualTo("orders-part");
    }

    @Test
    void shouldPreserveIndeterminateStorageOutcome() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        when(verifier.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.indeterminate("STORAGE_UNAVAILABLE")
        );

        ValidationRuleResult result = new PhysicalOutputIntegrityValidationRule(verifier).evaluate(context());

        assertThat(result.result()).isEqualTo("INDETERMINATE");
        assertThat(result.failedCount()).isZero();
        assertThat(result.diagnosticCode()).isEqualTo("STORAGE_UNAVAILABLE");
    }

    @Test
    void shouldBindClaimGenerationAndExecutionIdentityFromSnapshot() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        when(verifier.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.verified(null, null, null, null, null)
        );
        new PhysicalOutputIntegrityValidationRule(verifier).evaluate(context());

        org.mockito.ArgumentCaptor<PhysicalOutputVerifier.VerificationRequest> captor =
                org.mockito.ArgumentCaptor.forClass(PhysicalOutputVerifier.VerificationRequest.class);
        verify(verifier).verify(captor.capture());
        assertThat(captor.getValue().taskId()).isEqualTo("task-1");
        assertThat(captor.getValue().attemptId()).isEqualTo("attempt-1");
        assertThat(captor.getValue().fencingToken()).isEqualTo(7L);
        assertThat(captor.getValue().claimGeneration()).isEqualTo(3L);
        assertThat(captor.getValue().manifestDigest()).isEqualTo("a".repeat(64));
    }

    @Test
    void shouldForwardStorageEvidenceToPhysicalOutputVerifier() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        when(verifier.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.verified(null, null, null, null, null)
        );
        ValidationRuleContext context = new ValidationRuleContext(
                "run-1", "intent-1", "contract-v1", "manifest-1", "a".repeat(64),
                "quality", "v1", List.of(odsMember("DORIS", OdsOrderPocRow.STORAGE_PROFILE_ID)),
                Map.of("taskId", "task-1", "attemptId", "attempt-1",
                        "fencingToken", "7", "claimGeneration", "3")
        );

        new PhysicalOutputIntegrityValidationRule(verifier).evaluate(context);

        org.mockito.ArgumentCaptor<PhysicalOutputVerifier.VerificationRequest> captor =
                org.mockito.ArgumentCaptor.forClass(PhysicalOutputVerifier.VerificationRequest.class);
        verify(verifier).verify(captor.capture());
        OutputManifest.Member outputMember = captor.getValue().member();
        assertThat(outputMember.storageEngine()).isEqualTo("DORIS");
        assertThat(outputMember.storageProfileId()).isEqualTo(OdsOrderPocRow.STORAGE_PROFILE_ID);
    }

    @Test
    void shouldRejectOdsManifestWhenStorageEvidenceMissingFromSnapshot() {
        DataSource mustNotConnect = () -> {
            throw new SQLException("ODS evidence validation must not open Doris before rejecting missing storage fields");
        };
        PhysicalOutputIntegrityValidationRule rule =
                new PhysicalOutputIntegrityValidationRule(new DorisPhysicalOutputVerifier(mustNotConnect));
        ValidationRuleContext context = new ValidationRuleContext(
                "run-1", "intent-1", "contract-v1", "manifest-1", "a".repeat(64),
                "quality", "v1", List.of(odsMember(null, null)),
                Map.of("taskId", "task-1", "attemptId", "attempt-1",
                        "fencingToken", "7", "claimGeneration", "1")
        );

        ValidationRuleResult result = rule.evaluate(context);

        assertThat(result.result()).isEqualTo("FAILED");
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_ORDER_MANIFEST_EVIDENCE_INVALID");
    }

    @Test
    void shouldFailClosedWhenSnapshotLacksExecutionIdentity() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        ValidationRuleContext incomplete = new ValidationRuleContext(
                "run-1", "intent-1", "contract-v1", "manifest-1", "a".repeat(64),
                "quality", "v1", List.of(member()), Map.of()
        );

        assertThatThrownBy(() -> new PhysicalOutputIntegrityValidationRule(verifier).evaluate(incomplete))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ValidationRuleContext context() {
        return new ValidationRuleContext(
                "run-1", "intent-1", "contract-v1", "manifest-1", "a".repeat(64),
                "quality", "v1", List.of(member()),
                Map.of("taskId", "task-1", "attemptId", "attempt-1",
                        "fencingToken", "7", "claimGeneration", "3")
        );
    }

    private static ValidationRuleContext.ManifestMember member() {
        return new ValidationRuleContext.ManifestMember(
                "orders-part", "orders", "OBJECT",
                "localobject://task-1/attempt-1/7/3/objects/output.json",
                "sha256:" + "b".repeat(64), "c".repeat(64), "b".repeat(64), null, 12L,
                null, null
        );
    }

    private static ValidationRuleContext.ManifestMember odsMember(String storageEngine, String storageProfileId) {
        String digest = "b".repeat(64);
        return new ValidationRuleContext.ManifestMember(
                OdsOrderPocRow.TABLE,
                OdsOrderPocRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/1",
                "sha256:" + digest,
                OdsOrderPocRow.schemaDigest(),
                digest,
                1L,
                128L,
                storageEngine,
                storageProfileId
        );
    }
}
