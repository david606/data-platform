package com.mtx.dataplatform.platformmanagement.publication.poc;

import java.util.Objects;

public record OdsPublicationOrchestrationRequest(
        String taskControlBaseUrl,
        String platformManagementBaseUrl,
        String taskId,
        String attemptId,
        long fencingToken,
        String acceptedEventId,
        String callerScope,
        String idempotencyKey,
        String pipelineId,
        String pipelineVersion,
        String inputManifestRef,
        String inputManifestDigest,
        String actorId,
        String correlationId,
        String manifestContentDigest,
        boolean execute
) {
    public OdsPublicationOrchestrationRequest {
        Objects.requireNonNull(taskControlBaseUrl, "taskControlBaseUrl");
        Objects.requireNonNull(platformManagementBaseUrl, "platformManagementBaseUrl");
        requireText(taskId, "taskId");
        requireText(attemptId, "attemptId");
        requireText(acceptedEventId, "acceptedEventId");
        requireText(callerScope, "callerScope");
        requireText(idempotencyKey, "idempotencyKey");
        requireText(pipelineId, "pipelineId");
        requireText(pipelineVersion, "pipelineVersion");
        requireText(inputManifestRef, "inputManifestRef");
        requireText(inputManifestDigest, "inputManifestDigest");
        requireText(actorId, "actorId");
        requireText(correlationId, "correlationId");
        requireText(manifestContentDigest, "manifestContentDigest");
        if (fencingToken < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
        if (!manifestContentDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("manifestContentDigest must be lowercase SHA-256 hex");
        }
        if (!inputManifestDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("inputManifestDigest must be lowercase SHA-256 hex");
        }
    }

    public static String defaultIdempotencyKey(String taskId, String attemptId) {
        return "ods-poc-publication-" + taskId + "-" + attemptId;
    }

    public static String defaultCorrelationId(String taskId) {
        return "ods-poc-" + taskId;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}