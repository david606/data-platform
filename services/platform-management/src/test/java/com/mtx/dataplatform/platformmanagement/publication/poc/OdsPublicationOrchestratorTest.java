package com.mtx.dataplatform.platformmanagement.publication.poc;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsPublicationOrchestratorTest {

    private static final String MANIFEST_REF = "localmanifest://task/attempt/7/1/manifest.json";
    private static final String MANIFEST_DIGEST = "a".repeat(64);

    private RecordingApi api;
    private OdsPublicationOrchestrator orchestrator;
    private OdsPublicationOrchestrationRequest executeRequest;

    @BeforeEach
    void setUp() {
        api = new RecordingApi();
        orchestrator = new OdsPublicationOrchestrator(api, message -> { });
        executeRequest = baseRequest(true);
        seedHappyPath();
    }

    @Test
    void shouldCallPublicationApisInCanonicalOrderWhenExecuting() {
        orchestrator.run(executeRequest);

        assertThat(api.invocations).containsExactly(
                "GET_POINTER:dataset.poc.orders",
                "GET_ACCEPTED",
                "POST_WRITE_INTENT",
                "POST_MANIFEST",
                "POST_VALIDATION",
                "POST_PREPARE",
                "POST_PUBLISH",
                "GET_POINTER:dataset.poc.ods-orders",
                "GET_POINTER:dataset.poc.orders"
        );
    }

    @Test
    void shouldUseOdsDatasetAndContractOnWriteIntent() {
        orchestrator.run(executeRequest);

        OdsPublicationApi.CreateWriteIntentBody body = api.lastWriteIntentBody;
        assertThat(body.datasetId()).isEqualTo(OdsPublicationOrchestrationIds.ODS_DATASET_ID);
        assertThat(body.contractId()).isEqualTo(OdsPublicationOrchestrationIds.ODS_CONTRACT_ID);
        assertThat(body.contractVersion()).isEqualTo(OdsPublicationOrchestrationIds.ODS_CONTRACT_VERSION);
        assertThat(body.outputSchemaVersion()).isEqualTo(OdsPublicationOrchestrationIds.ODS_SCHEMA_VERSION);
        assertThat(body.contractDigest()).isEqualTo(OdsPublicationOrchestrationIds.ODS_CONTRACT_DIGEST);
        assertThat(body.contractDigest())
                .isEqualTo("80208bd6d597361b59c766e734ca33974d62e7284673b76cd45e6fc2e3b3c112");
    }

    @Test
    void shouldRegisterManifestUsingAcceptedResultRefNotClientOverride() {
        orchestrator.run(executeRequest);

        assertThat(api.lastManifestBody.manifestRef()).isEqualTo(MANIFEST_REF);
    }

    @Test
    void shouldBlockPublicationWhenValidationDoesNotPass() {
        api.validationResult = "FAILED";

        assertThatThrownBy(() -> orchestrator.run(executeRequest))
                .isInstanceOf(OdsPublicationOrchestrationException.class)
                .satisfies(exception -> {
                    var failure = (OdsPublicationOrchestrationException) exception;
                    assertThat(failure.step()).isEqualTo(OdsPublicationOrchestrationStep.RUN_VALIDATION);
                    assertThat(failure.failureType()).isEqualTo(OdsPublicationFailureType.DETERMINISTIC);
                });
        assertThat(api.invocations).doesNotContain("POST_PREPARE", "POST_PUBLISH");
    }

    @Test
    void shouldVerifyOdsPointerAfterPublishAndKeepWorkerPointerStable() {
        OdsPublicationOrchestrationResult result = orchestrator.run(executeRequest);

        assertThat(result.odsDatasetVersionId()).isEqualTo("ods-version-1");
        assertThat(result.workerPointerRevisionBefore()).isEqualTo(11L);
        assertThat(result.workerPointerRevisionAfter()).isEqualTo(11L);
    }

    @Test
    void shouldFailDeterministicallyWhenOdsPointerDatasetIdDoesNotMatch() {
        api.odsPointer = snapshot(
                "dataset.poc.orders",
                "ods-version-1",
                3L,
                "publication-1"
        );

        assertThatThrownBy(() -> orchestrator.run(executeRequest))
                .isInstanceOf(OdsPublicationOrchestrationException.class)
                .satisfies(exception -> {
                    var failure = (OdsPublicationOrchestrationException) exception;
                    assertThat(failure.step()).isEqualTo(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER);
                    assertThat(failure.failureType()).isEqualTo(OdsPublicationFailureType.DETERMINISTIC);
                });
    }

    @Test
    void shouldFailDeterministicallyWhenOdsPointerRevisionDoesNotMatch() {
        api.odsPointer = snapshot(
                OdsPublicationOrchestrationIds.ODS_DATASET_ID,
                "ods-version-1",
                99L,
                "publication-1"
        );

        assertThatThrownBy(() -> orchestrator.run(executeRequest))
                .isInstanceOf(OdsPublicationOrchestrationException.class)
                .satisfies(exception -> {
                    var failure = (OdsPublicationOrchestrationException) exception;
                    assertThat(failure.step()).isEqualTo(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER);
                    assertThat(failure.failureType()).isEqualTo(OdsPublicationFailureType.DETERMINISTIC);
                });
    }

    @Test
    void shouldUseStableIdempotencyKeyByDefault() {
        assertThat(OdsPublicationOrchestrationRequest.defaultIdempotencyKey("task-1", "attempt-2"))
                .isEqualTo("ods-poc-publication-task-1-attempt-2");
        assertThat(baseRequest(true).idempotencyKey()).isEqualTo("ods-key-1");
    }

    @Test
    void dryRunShouldNotInvokeMutatingApis() {
        OdsPublicationOrchestrationResult result = orchestrator.run(baseRequest(false));

        assertThat(result.executed()).isFalse();
        assertThat(api.invocations).containsExactly(
                "GET_POINTER:dataset.poc.orders",
                "GET_ACCEPTED"
        );
        assertThat(result.steps().stream().filter(OdsPublicationStepRecord::executed).map(OdsPublicationStepRecord::step))
                .containsExactly(OdsPublicationOrchestrationStep.FETCH_ACCEPTED_EXECUTION_RESULT);
        assertThat(result.steps().stream()
                .filter(s -> s.step() == OdsPublicationOrchestrationStep.SNAPSHOT_WORKER_POINTER)
                .findFirst()
                .orElseThrow()
                .executed()).isFalse();
    }

    @Test
    void shouldSanitizeSecretsFromLoggedAndErrorMessages() {
        String sanitized = OdsPublicationLogSanitizer.sanitize(
                "HTTP failed password=super-secret token=abc123 for jdbc:mysql://user:pass@host/db");
        assertThat(sanitized).doesNotContain("super-secret", "abc123", "pass@");
        assertThat(sanitized).contains("password=***", "token=***");
    }

    private OdsPublicationOrchestrationRequest baseRequest(boolean execute) {
        return new OdsPublicationOrchestrationRequest(
                "http://task-control",
                "http://platform-management",
                "task-1",
                "attempt-1",
                7L,
                "event-result-1",
                "ods-scope",
                "ods-key-1",
                "pipeline-1",
                "v1",
                "input://manifest",
                "b".repeat(64),
                "actor-1",
                "corr-1",
                MANIFEST_DIGEST,
                execute
        );
    }

    private void seedHappyPath() {
        api.workerPointer = snapshot(
                OdsPublicationOrchestrationIds.WORKER_OUTPUT_DATASET_ID,
                "worker-version",
                11L,
                "pub-worker"
        );
        api.odsPointer = snapshot(
                OdsPublicationOrchestrationIds.ODS_DATASET_ID,
                "ods-version-1",
                3L,
                "publication-1"
        );
        api.accepted = new AcceptedExecutionResult(
                "task-1", "attempt-1", 7L, "event-result-1", "SUCCEEDED",
                MANIFEST_REF, "c".repeat(64), null, null, LocalDateTime.now()
        );
        api.validationResult = "PASSED";
    }

    private static PublishedDatasetSnapshot snapshot(
            String datasetId,
            String versionId,
            long revision,
            String publicationId
    ) {
        PublishedDatasetSnapshot.Member member = new PublishedDatasetSnapshot.Member(
                "part-1",
                "orders",
                "TABLE",
                "doris://poc/" + datasetId,
                "object-v1",
                "e".repeat(64),
                null,
                1L,
                64L
        );
        return new PublishedDatasetSnapshot(
                datasetId,
                versionId,
                "v1",
                publicationId,
                "STANDARD",
                revision,
                "manifest-1",
                "d".repeat(64),
                "1",
                1L,
                OdsPublicationOrchestrationIds.ODS_SCHEMA_VERSION,
                OdsPublicationOrchestrationIds.ODS_CONTRACT_ID,
                OdsPublicationOrchestrationIds.ODS_CONTRACT_VERSION,
                OdsPublicationOrchestrationIds.ODS_CONTRACT_DIGEST,
                1,
                LocalDateTime.now(),
                List.of(member)
        );
    }

  private static final class RecordingApi implements OdsPublicationApi {
        private final List<String> invocations = new ArrayList<>();
        private PublishedDatasetSnapshot workerPointer;
        private PublishedDatasetSnapshot odsPointer;
        private AcceptedExecutionResult accepted;
        private String validationResult = "PASSED";
        private CreateWriteIntentBody lastWriteIntentBody;
        private RegisterManifestBody lastManifestBody;

        @Override
        public PublishedDatasetSnapshot getPublishedPointer(String platformManagementBaseUrl, String datasetId) {
            invocations.add("GET_POINTER:" + datasetId);
            return OdsPublicationOrchestrationIds.WORKER_OUTPUT_DATASET_ID.equals(datasetId)
                    ? workerPointer : odsPointer;
        }

        @Override
        public AcceptedExecutionResult fetchAcceptedExecutionResult(
                String taskControlBaseUrl,
                String taskId,
                String attemptId,
                long fencingToken,
                String acceptedEventId
        ) {
            invocations.add("GET_ACCEPTED");
            return accepted;
        }

        @Override
        public WriteIntentResponse createWriteIntent(String platformManagementBaseUrl, CreateWriteIntentBody body) {
            invocations.add("POST_WRITE_INTENT");
            lastWriteIntentBody = body;
            return new WriteIntentResponse("intent-1", body.datasetId(), "OPEN");
        }

        @Override
        public ManifestRegistrationResponse registerManifest(
                String platformManagementBaseUrl,
                String writeIntentId,
                RegisterManifestBody body
        ) {
            invocations.add("POST_MANIFEST");
            lastManifestBody = body;
            return new ManifestRegistrationResponse("manifest-1", body.manifestRef(), "OUTPUT_REGISTERED");
        }

        @Override
        public ValidationResponse runValidation(
                String platformManagementBaseUrl,
                String writeIntentId,
                ValidationBody body
        ) {
            invocations.add("POST_VALIDATION");
            return new ValidationResponse("validation-1", validationResult, "READY_TO_PUBLISH");
        }

        @Override
        public PreparationResponse preparePublication(
                String platformManagementBaseUrl,
                String writeIntentId,
                PreparePublicationBody body
        ) {
            invocations.add("POST_PREPARE");
            return new PreparationResponse("publication-1", "ods-version-1", "PREPARED");
        }

        @Override
        public PublishResponse publish(String platformManagementBaseUrl, String publicationId) {
            invocations.add("POST_PUBLISH");
            return new PublishResponse(
                    publicationId,
                    OdsPublicationOrchestrationIds.ODS_DATASET_ID,
                    "ods-version-1",
                    3L
            );
        }
    }
}