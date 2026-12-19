package com.mtx.dataplatform.platformmanagement.publication.poc;

import java.util.List;

/**
 * 命令行位置参数解析：8 个必填，后 2 个可选（idempotencyKey、correlationId）。
 */
public record OdsPublicationCliPositionalArgs(
        String taskId,
        String attemptId,
        long fencingToken,
        String acceptedEventId,
        String manifestContentDigest,
        String inputManifestRef,
        String inputManifestDigest,
        String pipelineId,
        String idempotencyKey,
        String correlationId
) {
    public static final int MIN_POSITIONAL_COUNT = 8;
    public static final int MAX_POSITIONAL_COUNT = 10;

    public static OdsPublicationCliPositionalArgs parse(List<String> positional) {
        if (positional == null || positional.size() < MIN_POSITIONAL_COUNT) {
            throw new CliArgumentException("At least " + MIN_POSITIONAL_COUNT + " positional arguments are required");
        }
        if (positional.size() > MAX_POSITIONAL_COUNT) {
            throw new CliArgumentException("At most " + MAX_POSITIONAL_COUNT + " positional arguments are allowed");
        }
        String taskId = positional.get(0);
        String attemptId = positional.get(1);
        long fencingToken = Long.parseLong(positional.get(2));
        String idempotencyKey = positional.size() > 8
                ? positional.get(8)
                : OdsPublicationOrchestrationRequest.defaultIdempotencyKey(taskId, attemptId);
        String correlationId = positional.size() > 9
                ? positional.get(9)
                : OdsPublicationOrchestrationRequest.defaultCorrelationId(taskId);
        return new OdsPublicationCliPositionalArgs(
                taskId,
                attemptId,
                fencingToken,
                positional.get(3),
                positional.get(4),
                positional.get(5),
                positional.get(6),
                positional.get(7),
                idempotencyKey,
                correlationId
        );
    }

    public static final class CliArgumentException extends RuntimeException {
        public CliArgumentException(String message) {
            super(message);
        }
    }
}