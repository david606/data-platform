package com.mtx.dataplatform.platformmanagement.publication.validation;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.platformmanagement.publication.manifest.LocalFilePhysicalOutputVerifier;
import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** PHYSICAL_OUTPUT_INTEGRITY/2 与 DATA_PLATFORM_POC/2 的规则、状态映射和版本选择测试。 */
class PhysicalOutputIntegrityV2ValidationRuleTest {

    private static final String LOCATOR = "localobject://task-1/attempt-1/7/3/objects/worker-output.json";

    @TempDir
    Path root;

    @Test
    void declaresTheApprovedRuleIdentityAndKeepsV1Untouched() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);

        var v2 = new PhysicalOutputIntegrityV2ValidationRule(verifier);
        var v1 = new PhysicalOutputIntegrityValidationRule(verifier);

        assertThat(v2.ruleId()).isEqualTo("PHYSICAL_OUTPUT_INTEGRITY");
        assertThat(v2.ruleVersion()).isEqualTo("2");
        assertThat(v1.ruleId()).isEqualTo("PHYSICAL_OUTPUT_INTEGRITY");
        assertThat(v1.ruleVersion()).isEqualTo("1");
        assertThat(PocValidationRuleSetConfiguration.RULE_SET_ID).isEqualTo("DATA_PLATFORM_POC");
        assertThat(PocValidationRuleSetConfiguration.RULE_SET_VERSION).isEqualTo("1");
        assertThat(PocValidationRuleSetConfiguration.RULE_SET_VERSION_V2).isEqualTo("2");
    }

    @Test
    void usesTheV2VerifierEntryAndMapsOutcomes() {
        PhysicalOutputVerifier verifier = mock(PhysicalOutputVerifier.class);
        var rule = new PhysicalOutputIntegrityV2ValidationRule(verifier);

        when(verifier.verifyWorkerOutputV2(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.verified("sha256:x", "s", "c", 1L, 10L));
        ValidationRuleResult passed = rule.evaluate(context(1L, 10L, PocReadModel.workerOutputSchemaDigestV2(),
                "b".repeat(64)));
        assertThat(passed.result()).isEqualTo("PASSED");
        assertThat(passed.ruleVersion()).isEqualTo("2");

        when(verifier.verifyWorkerOutputV2(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.mismatch(
                        "WORKER_OUTPUT_ORDER_ID_BLANK", null, null, null, null, null));
        ValidationRuleResult failed = rule.evaluate(context(1L, 10L, PocReadModel.workerOutputSchemaDigestV2(),
                "b".repeat(64)));
        assertThat(failed.result()).isEqualTo("FAILED");
        assertThat(failed.diagnosticCode()).isEqualTo("WORKER_OUTPUT_ORDER_ID_BLANK");

        when(verifier.verifyWorkerOutputV2(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.indeterminate("PHYSICAL_OBJECT_READ_UNAVAILABLE"));
        ValidationRuleResult indeterminate = rule.evaluate(context(1L, 10L,
                PocReadModel.workerOutputSchemaDigestV2(), "b".repeat(64)));
        assertThat(indeterminate.result()).isEqualTo("INDETERMINATE");
        assertThat(indeterminate.failedCount()).isZero();

        verify(verifier, never()).verify(any());
    }

    @Test
    void passesValidPhysicalContentEndToEndThroughTheRealLocalVerifier() throws Exception {
        String content = "{\"rows\":[{\"order_id\":\"A-1\"}],\"note\":\"extra\"}";
        byte[] bytes = write(content);
        var rule = new PhysicalOutputIntegrityV2ValidationRule(new LocalFilePhysicalOutputVerifier(root.toString()));

        ValidationRuleResult result = rule.evaluate(context(
                1L, bytes.length, PocReadModel.workerOutputSchemaDigestV2(), sha256(bytes)));

        assertThat(result.result()).isEqualTo("PASSED");
        assertThat(result.evaluatedCount()).isEqualTo(1L);
    }

    @Test
    void failsDeterministicContentViolationsEvenWhenDigestAndSizeAreConsistent() throws Exception {
        byte[] bytes = write("{\"rows\":[{\"order_id\":\"\"}]}");
        var rule = new PhysicalOutputIntegrityV2ValidationRule(new LocalFilePhysicalOutputVerifier(root.toString()));

        ValidationRuleResult result = rule.evaluate(context(
                1L, bytes.length, PocReadModel.workerOutputSchemaDigestV2(), sha256(bytes)));

        assertThat(result.result()).isEqualTo("FAILED");
        assertThat(result.diagnosticCode()).isEqualTo("WORKER_OUTPUT_ORDER_ID_BLANK");
        assertThat(result.failedCount()).isEqualTo(1L);
    }

    @Test
    void failsRowCountDriftAndMissingObjectButKeepsUnreadableStorageIndeterminate() throws Exception {
        String content = "{\"rows\":[{\"order_id\":\"A-1\"}]}";
        byte[] bytes = write(content);
        var rule = new PhysicalOutputIntegrityV2ValidationRule(new LocalFilePhysicalOutputVerifier(root.toString()));
        String schema = PocReadModel.workerOutputSchemaDigestV2();

        assertThat(rule.evaluate(context(9L, bytes.length, schema, sha256(bytes))).diagnosticCode())
                .isEqualTo("ROW_COUNT_MISMATCH");

        Path file = root.resolve("task-1/attempt-1/7/3/objects/worker-output.json");
        Files.delete(file);
        ValidationRuleResult missing = rule.evaluate(context(1L, bytes.length, schema, sha256(bytes)));
        assertThat(missing.result()).isEqualTo("FAILED");
        assertThat(missing.diagnosticCode()).isEqualTo("PHYSICAL_OBJECT_NOT_FOUND");

        Files.createDirectories(file);
        ValidationRuleResult unreadable = rule.evaluate(context(1L, bytes.length, schema, sha256(bytes)));
        assertThat(unreadable.result()).isEqualTo("INDETERMINATE");
        assertThat(unreadable.failedCount()).isZero();
    }

    @Test
    void v1RuleStillAcceptsHistoricalOpaqueEvidenceAndRejectsV2Manifests() throws Exception {
        byte[] opaque = write("opaque-v1-output");
        var verifier = new LocalFilePhysicalOutputVerifier(root.toString());
        String legacySchema = sha256("worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8));
        var v1Rule = new PhysicalOutputIntegrityValidationRule(verifier);

        ValidationRuleResult historical = v1Rule.evaluate(context(null, opaque.length, legacySchema, sha256(opaque)));
        assertThat(historical.result()).isEqualTo("PASSED");
        assertThat(historical.ruleVersion()).isEqualTo("1");

        ValidationRuleResult v2Manifest = v1Rule.evaluate(context(
                1L, opaque.length, PocReadModel.workerOutputSchemaDigestV2(), sha256(opaque)));
        assertThat(v2Manifest.result()).isEqualTo("FAILED");
        assertThat(v2Manifest.diagnosticCode()).isEqualTo("SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH");

        var v2Rule = new PhysicalOutputIntegrityV2ValidationRule(verifier);
        ValidationRuleResult v1OnV2Rule = v2Rule.evaluate(context(null, opaque.length, legacySchema, sha256(opaque)));
        assertThat(v1OnV2Rule.result()).isEqualTo("FAILED");
        assertThat(v1OnV2Rule.diagnosticCode()).isEqualTo("SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH");
    }

    @Test
    void controllerDefaultsToRuleSetOneAllowsTwoAndRejectsAnythingElse() {
        ValidationRunExecutionCoordinator coordinator = mock(ValidationRunExecutionCoordinator.class);
        var controller = new ValidationRunExecutionController(coordinator);
        when(coordinator.execute(any())).thenThrow(new StopAfterCapture());
        var captor = org.mockito.ArgumentCaptor.forClass(
                ValidationRunExecutionCoordinator.ExecuteValidationRunCommand.class);

        assertThatThrownBy(() -> controller.execute("wi-1",
                new ValidationRunExecutionController.ExecuteValidationRequest("actor", "corr")))
                .isInstanceOf(StopAfterCapture.class);
        assertThatThrownBy(() -> controller.execute("wi-1",
                new ValidationRunExecutionController.ExecuteValidationRequest("actor", "corr", "2")))
                .isInstanceOf(StopAfterCapture.class);
        verify(coordinator, org.mockito.Mockito.times(2)).execute(captor.capture());
        assertThat(captor.getAllValues()).extracting(
                ValidationRunExecutionCoordinator.ExecuteValidationRunCommand::ruleSetId,
                ValidationRunExecutionCoordinator.ExecuteValidationRunCommand::ruleSetVersion)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("DATA_PLATFORM_POC", "1"),
                        org.assertj.core.groups.Tuple.tuple("DATA_PLATFORM_POC", "2"));

        for (String invalid : List.of("3", "", "latest", "01")) {
            assertThatThrownBy(() -> controller.execute("wi-1",
                    new ValidationRunExecutionController.ExecuteValidationRequest("actor", "corr", invalid)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("ruleSetVersion must be one of 1, 2");
        }
    }

    private static final class StopAfterCapture extends RuntimeException { }

    private byte[] write(String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        Path file = root.resolve("task-1/attempt-1/7/3/objects/worker-output.json");
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
        return bytes;
    }

    private static ValidationRuleContext context(Long rowCount, long byteSize, String schemaDigest, String contentDigest) {
        var member = new ValidationRuleContext.ManifestMember(
                "worker-output.json", "worker-output", "OBJECT", LOCATOR,
                "sha256:" + contentDigest, schemaDigest, contentDigest, rowCount, byteSize, null, null);
        return new ValidationRuleContext(
                "run-1", "intent-1", "contract-v2", "manifest-1", "a".repeat(64),
                "DATA_PLATFORM_POC", "2", List.of(member),
                Map.of("taskId", "task-1", "attemptId", "attempt-1", "fencingToken", "7", "claimGeneration", "3"));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
