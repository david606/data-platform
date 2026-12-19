package com.mtx.dataplatform.platformmanagement.publication.poc;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Doris ODS Order 发布的最小编排：复用 Platform Management / Task Control 已有内部 API。
 */
public final class OdsPublicationOrchestrator {

    private final OdsPublicationApi api;
    private final Consumer<String> log;

    public OdsPublicationOrchestrator(OdsPublicationApi api, Consumer<String> log) {
        this.api = Objects.requireNonNull(api, "api");
        this.log = log == null ? message -> { } : log;
    }

    public OdsPublicationOrchestrationResult run(OdsPublicationOrchestrationRequest request) {
        List<OdsPublicationStepRecord> steps = new ArrayList<>();
        String writeIntentId = null;
        String manifestId = null;
        String validationRunId = null;
        String publicationId = null;
        String odsDatasetVersionId = null;
        long odsPointerRevision = 0L;

        PublishedDatasetSnapshot workerBefore = recordPointer(
                request,
                steps,
                OdsPublicationOrchestrationStep.SNAPSHOT_WORKER_POINTER,
                OdsPublicationOrchestrationIds.WORKER_OUTPUT_DATASET_ID,
                "baseline"
        );
        long workerRevisionBefore = workerBefore.pointerRevision();

        AcceptedExecutionResult accepted = fetchAccepted(request, steps);
        String manifestRef = requireManifestRefFromAccepted(accepted);

        if (!request.execute()) {
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.CREATE_WRITE_INTENT,
                    "datasetId=" + OdsPublicationOrchestrationIds.ODS_DATASET_ID));
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.REGISTER_MANIFEST,
                    "manifestRef=" + manifestRef));
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.RUN_VALIDATION, "await PASSED"));
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.PREPARE_PUBLICATION, "after validation"));
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.PUBLISH_DATASET, "publication publish"));
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER,
                    OdsPublicationOrchestrationIds.ODS_DATASET_ID));
            steps.add(dryRunStep(OdsPublicationOrchestrationStep.VERIFY_WORKER_POINTER_UNCHANGED,
                    "revision=" + workerRevisionBefore));
            logSummary(false, steps);
            return new OdsPublicationOrchestrationResult(
                    false, null, null, null, null, null, 0L,
                    workerRevisionBefore, workerRevisionBefore, List.copyOf(steps)
            );
        }

        OdsPublicationApi.WriteIntentResponse writeIntent = createWriteIntent(request, steps, accepted);
        writeIntentId = writeIntent.writeIntentId();
        if (!OdsPublicationOrchestrationIds.ODS_DATASET_ID.equals(writeIntent.datasetId())) {
            throw deterministic(OdsPublicationOrchestrationStep.CREATE_WRITE_INTENT,
                    "Write Intent datasetId must be " + OdsPublicationOrchestrationIds.ODS_DATASET_ID);
        }

        OdsPublicationApi.ManifestRegistrationResponse manifest = registerManifest(
                request, steps, writeIntentId, manifestRef);
        manifestId = manifest.manifestId();

        OdsPublicationApi.ValidationResponse validation = runValidation(request, steps, writeIntentId);
        validationRunId = validation.validationRunId();
        if (!"PASSED".equals(validation.result())) {
            throw deterministic(OdsPublicationOrchestrationStep.RUN_VALIDATION,
                    "Validation result must be PASSED before publication; actual="
                            + validation.result() + " intentState=" + validation.intentState());
        }

        OdsPublicationApi.PreparationResponse preparation = preparePublication(request, steps, writeIntentId);
        publicationId = preparation.publicationId();
        odsDatasetVersionId = preparation.datasetVersionId();

        OdsPublicationApi.PublishResponse published = publish(request, steps, publicationId);
        odsPointerRevision = published.pointerRevision();

        PublishedDatasetSnapshot odsPointer = recordPointer(
                request,
                steps,
                OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER,
                OdsPublicationOrchestrationIds.ODS_DATASET_ID,
                published.datasetVersionId()
        );
        verifyOdsPublishedPointerMatches(published, odsPointer);

        PublishedDatasetSnapshot workerAfter = recordPointer(
                request,
                steps,
                OdsPublicationOrchestrationStep.VERIFY_WORKER_POINTER_UNCHANGED,
                OdsPublicationOrchestrationIds.WORKER_OUTPUT_DATASET_ID,
                "after-ods-publish"
        );
        if (workerAfter.pointerRevision() != workerRevisionBefore
                || !workerBefore.datasetVersionId().equals(workerAfter.datasetVersionId())) {
            throw deterministic(OdsPublicationOrchestrationStep.VERIFY_WORKER_POINTER_UNCHANGED,
                    "Worker Output pointer changed during ODS publication");
        }

        logSummary(true, steps);
        return new OdsPublicationOrchestrationResult(
                true, writeIntentId, manifestId, validationRunId, publicationId,
                odsDatasetVersionId, odsPointerRevision,
                workerRevisionBefore, workerAfter.pointerRevision(), List.copyOf(steps)
        );
    }

    private AcceptedExecutionResult fetchAccepted(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps
    ) {
        try {
            AcceptedExecutionResult accepted = api.fetchAcceptedExecutionResult(
                    request.taskControlBaseUrl(),
                    request.taskId(),
                    request.attemptId(),
                    request.fencingToken(),
                    request.acceptedEventId()
            );
            if (!"SUCCEEDED".equals(accepted.outcome())) {
                throw deterministic(OdsPublicationOrchestrationStep.FETCH_ACCEPTED_EXECUTION_RESULT,
                        "Accepted execution outcome must be SUCCEEDED");
            }
            steps.add(new OdsPublicationStepRecord(
                    OdsPublicationOrchestrationStep.FETCH_ACCEPTED_EXECUTION_RESULT,
                    true, "OK", "outcome=SUCCEEDED",
                    accepted.eventId()
            ));
            return accepted;
        } catch (OdsPublicationApi.ApiCallException exception) {
            throw wrapApi(OdsPublicationOrchestrationStep.FETCH_ACCEPTED_EXECUTION_RESULT, exception);
        }
    }

    private static String requireManifestRefFromAccepted(AcceptedExecutionResult accepted) {
        String manifestRef = accepted.outputManifestRef();
        if (manifestRef == null || manifestRef.isBlank()) {
            throw new OdsPublicationOrchestrationException(
                    OdsPublicationOrchestrationStep.FETCH_ACCEPTED_EXECUTION_RESULT,
                    OdsPublicationFailureType.DETERMINISTIC,
                    "Accepted execution result does not contain outputManifestRef"
            );
        }
        return manifestRef;
    }

    private OdsPublicationApi.WriteIntentResponse createWriteIntent(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps,
            AcceptedExecutionResult accepted
    ) {
        try {
            OdsPublicationApi.WriteIntentResponse response = api.createWriteIntent(
                    request.platformManagementBaseUrl(),
                    new OdsPublicationApi.CreateWriteIntentBody(
                            OdsPublicationOrchestrationIds.ODS_DATASET_ID,
                            request.taskId(),
                            request.attemptId(),
                            request.fencingToken(),
                            accepted.eventId(),
                            request.callerScope(),
                            request.idempotencyKey(),
                            request.pipelineId(),
                            request.pipelineVersion(),
                            request.inputManifestRef(),
                            request.inputManifestDigest(),
                            OdsPublicationOrchestrationIds.ODS_CONTRACT_ID,
                            OdsPublicationOrchestrationIds.ODS_CONTRACT_VERSION,
                            OdsPublicationOrchestrationIds.ODS_SCHEMA_VERSION,
                            OdsPublicationOrchestrationIds.ODS_CONTRACT_DIGEST,
                            request.actorId()
                    )
            );
            steps.add(new OdsPublicationStepRecord(
                    OdsPublicationOrchestrationStep.CREATE_WRITE_INTENT,
                    true, response.status(), "datasetId=" + response.datasetId(),
                    response.writeIntentId()
            ));
            return response;
        } catch (OdsPublicationApi.ApiCallException exception) {
            throw wrapApi(OdsPublicationOrchestrationStep.CREATE_WRITE_INTENT, exception);
        }
    }

    private OdsPublicationApi.ManifestRegistrationResponse registerManifest(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps,
            String writeIntentId,
            String manifestRefFromAccepted
    ) {
        try {
            OdsPublicationApi.ManifestRegistrationResponse response = api.registerManifest(
                    request.platformManagementBaseUrl(),
                    writeIntentId,
                    new OdsPublicationApi.RegisterManifestBody(
                            manifestRefFromAccepted,
                            request.manifestContentDigest(),
                            request.actorId()
                    )
            );
            if (!manifestRefFromAccepted.equals(response.manifestRef())) {
                throw deterministic(OdsPublicationOrchestrationStep.REGISTER_MANIFEST,
                        "Registered manifest ref must match Accepted Result");
            }
            steps.add(new OdsPublicationStepRecord(
                    OdsPublicationOrchestrationStep.REGISTER_MANIFEST,
                    true, response.status(), "manifestRef=" + response.manifestRef(),
                    response.manifestId()
            ));
            return response;
        } catch (OdsPublicationApi.ApiCallException exception) {
            throw wrapApi(OdsPublicationOrchestrationStep.REGISTER_MANIFEST, exception);
        }
    }

    private OdsPublicationApi.ValidationResponse runValidation(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps,
            String writeIntentId
    ) {
        try {
            OdsPublicationApi.ValidationResponse response = api.runValidation(
                    request.platformManagementBaseUrl(),
                    writeIntentId,
                    new OdsPublicationApi.ValidationBody(request.actorId(), request.correlationId())
            );
            steps.add(new OdsPublicationStepRecord(
                    OdsPublicationOrchestrationStep.RUN_VALIDATION,
                    true, response.result(), "intentState=" + response.intentState(),
                    response.validationRunId()
            ));
            return response;
        } catch (OdsPublicationApi.ApiCallException exception) {
            throw wrapApi(OdsPublicationOrchestrationStep.RUN_VALIDATION, exception);
        }
    }

    private OdsPublicationApi.PreparationResponse preparePublication(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps,
            String writeIntentId
    ) {
        try {
            OdsPublicationApi.PreparationResponse response = api.preparePublication(
                    request.platformManagementBaseUrl(),
                    writeIntentId,
                    new OdsPublicationApi.PreparePublicationBody(request.actorId())
            );
            steps.add(new OdsPublicationStepRecord(
                    OdsPublicationOrchestrationStep.PREPARE_PUBLICATION,
                    true, response.status(), "datasetVersionId=" + response.datasetVersionId(),
                    response.publicationId()
            ));
            return response;
        } catch (OdsPublicationApi.ApiCallException exception) {
            throw wrapApi(OdsPublicationOrchestrationStep.PREPARE_PUBLICATION, exception);
        }
    }

    private OdsPublicationApi.PublishResponse publish(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps,
            String publicationId
    ) {
        try {
            OdsPublicationApi.PublishResponse response = api.publish(
                    request.platformManagementBaseUrl(), publicationId);
            steps.add(new OdsPublicationStepRecord(
                    OdsPublicationOrchestrationStep.PUBLISH_DATASET,
                    true, "COMMITTED",
                    "datasetId=" + response.datasetId(),
                    response.publicationId()
            ));
            return response;
        } catch (OdsPublicationApi.ApiCallException exception) {
            throw wrapApi(OdsPublicationOrchestrationStep.PUBLISH_DATASET, exception);
        }
    }

    private PublishedDatasetSnapshot recordPointer(
            OdsPublicationOrchestrationRequest request,
            List<OdsPublicationStepRecord> steps,
            OdsPublicationOrchestrationStep step,
            String datasetId,
            String detail
    ) {
        try {
            PublishedDatasetSnapshot snapshot = api.getPublishedPointer(
                    request.platformManagementBaseUrl(), datasetId);
            steps.add(new OdsPublicationStepRecord(
                    step, request.execute(), "OK",
                    "datasetVersionId=" + snapshot.datasetVersionId() + " revision="
                            + snapshot.pointerRevision() + " detail=" + detail,
                    snapshot.publicationId()
            ));
            return snapshot;
        } catch (OdsPublicationApi.ApiCallException exception) {
            if (step == OdsPublicationOrchestrationStep.SNAPSHOT_WORKER_POINTER
                    || step == OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER) {
                throw wrapApi(step, exception);
            }
            throw wrapApi(step, exception);
        }
    }

    private static OdsPublicationStepRecord dryRunStep(OdsPublicationOrchestrationStep step, String detail) {
        return new OdsPublicationStepRecord(step, false, "DRY_RUN", detail, null);
    }

    private void logSummary(boolean executed, List<OdsPublicationStepRecord> steps) {
        log.accept("ods-publication-orchestration mode=" + (executed ? "execute" : "dry-run"));
        for (OdsPublicationStepRecord step : steps) {
            log.accept(OdsPublicationLogSanitizer.sanitize(
                    step.step().name() + " executed=" + step.executed()
                            + " status=" + step.status()
                            + " id=" + step.relatedId()
                            + " detail=" + step.detail()));
        }
    }

    private static void verifyOdsPublishedPointerMatches(
            OdsPublicationApi.PublishResponse published,
            PublishedDatasetSnapshot pointer
    ) {
        if (!OdsPublicationOrchestrationIds.ODS_DATASET_ID.equals(pointer.datasetId())) {
            throw deterministic(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER,
                    "Published pointer datasetId must be " + OdsPublicationOrchestrationIds.ODS_DATASET_ID);
        }
        if (!published.publicationId().equals(pointer.publicationId())) {
            throw deterministic(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER,
                    "Published pointer publicationId does not match publish response");
        }
        if (!published.datasetVersionId().equals(pointer.datasetVersionId())) {
            throw deterministic(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER,
                    "Published pointer datasetVersionId does not match publish response");
        }
        if (published.pointerRevision() != pointer.pointerRevision()) {
            throw deterministic(OdsPublicationOrchestrationStep.VERIFY_ODS_PUBLISHED_POINTER,
                    "Published pointer revision does not match publish response");
        }
    }

    private static OdsPublicationOrchestrationException deterministic(
            OdsPublicationOrchestrationStep step,
            String message
    ) {
        return new OdsPublicationOrchestrationException(
                step, OdsPublicationFailureType.DETERMINISTIC, message);
    }

    private static OdsPublicationOrchestrationException wrapApi(
            OdsPublicationOrchestrationStep step,
            OdsPublicationApi.ApiCallException exception
    ) {
        OdsPublicationFailureType type = exception.transientFailure()
                ? OdsPublicationFailureType.TRANSIENT : OdsPublicationFailureType.DETERMINISTIC;
        return new OdsPublicationOrchestrationException(
                step, type, OdsPublicationLogSanitizer.sanitize(exception.getMessage()), exception);
    }
}