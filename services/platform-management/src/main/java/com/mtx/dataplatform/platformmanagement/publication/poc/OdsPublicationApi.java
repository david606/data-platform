package com.mtx.dataplatform.platformmanagement.publication.poc;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;

/**
 * 现有内部 HTTP API 的薄封装，供编排器与测试替身实现。
 */
public interface OdsPublicationApi {

    PublishedDatasetSnapshot getPublishedPointer(String platformManagementBaseUrl, String datasetId);

    AcceptedExecutionResult fetchAcceptedExecutionResult(
            String taskControlBaseUrl,
            String taskId,
            String attemptId,
            long fencingToken,
            String acceptedEventId
    );

    WriteIntentResponse createWriteIntent(String platformManagementBaseUrl, CreateWriteIntentBody body);

    ManifestRegistrationResponse registerManifest(
            String platformManagementBaseUrl,
            String writeIntentId,
            RegisterManifestBody body
    );

    ValidationResponse runValidation(
            String platformManagementBaseUrl,
            String writeIntentId,
            ValidationBody body
    );

    PreparationResponse preparePublication(
            String platformManagementBaseUrl,
            String writeIntentId,
            PreparePublicationBody body
    );

    PublishResponse publish(String platformManagementBaseUrl, String publicationId);

    record CreateWriteIntentBody(
            String datasetId,
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String callerScope,
            String idempotencyKey,
            String pipelineId,
            String pipelineVersion,
            String inputManifestRef,
            String inputManifestDigest,
            String contractId,
            String contractVersion,
            String outputSchemaVersion,
            String contractDigest,
            String actorId
    ) {
    }

    record WriteIntentResponse(
            String writeIntentId,
            String datasetId,
            String status
    ) {
    }

    record RegisterManifestBody(String manifestRef, String manifestDigest, String actorId) {
    }

    record ManifestRegistrationResponse(
            String manifestId,
            String manifestRef,
            String status
    ) {
    }

    record ValidationBody(String actorId, String correlationId) {
    }

    record ValidationResponse(String validationRunId, String result, String intentState) {
    }

    record PreparePublicationBody(String actorId) {
    }

    record PreparationResponse(String publicationId, String datasetVersionId, String status) {
    }

    record PublishResponse(String publicationId, String datasetId, String datasetVersionId, long pointerRevision) {
    }

    /**
     * HTTP 调用失败时携带可重试性判断依据。
     */
    final class ApiCallException extends RuntimeException {
        private final int statusCode;
        private final boolean transientFailure;

        public ApiCallException(int statusCode, boolean transientFailure, String message) {
            this(statusCode, transientFailure, message, null);
        }

        public ApiCallException(int statusCode, boolean transientFailure, String message, Throwable cause) {
            super(message, cause);
            this.statusCode = statusCode;
            this.transientFailure = transientFailure;
        }

        public int statusCode() {
            return statusCode;
        }

        public boolean transientFailure() {
            return transientFailure;
        }
    }
}