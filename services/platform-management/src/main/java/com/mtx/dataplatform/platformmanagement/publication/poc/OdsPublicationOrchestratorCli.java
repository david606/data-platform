package com.mtx.dataplatform.platformmanagement.publication.poc;

import java.util.ArrayList;
import java.util.List;

/**
 * 命令行入口：默认 dry-run；传入 {@code --execute} 才会调用写接口。
 */
public final class OdsPublicationOrchestratorCli {

    private OdsPublicationOrchestratorCli() {
    }

    public static void main(String[] args) {
        boolean execute = false;
        List<String> positional = new ArrayList<>();
        for (String arg : args) {
            if ("--execute".equals(arg)) {
                execute = true;
            } else if ("--help".equals(arg) || "-h".equals(arg)) {
                printUsage();
                return;
            } else {
                positional.add(arg);
            }
        }
        if (positional.size() < 10) {
            printUsage();
            System.exit(2);
        }
        String taskControlBaseUrl = env("TASK_CONTROL_BASE_URL", "http://127.0.0.1:8087");
        String platformManagementBaseUrl = env("PLATFORM_MANAGEMENT_BASE_URL", "http://127.0.0.1:8083");
        String taskId = positional.get(0);
        String attemptId = positional.get(1);
        long fencingToken = Long.parseLong(positional.get(2));
        String acceptedEventId = positional.get(3);
        String manifestContentDigest = positional.get(4);
        String inputManifestRef = positional.get(5);
        String inputManifestDigest = positional.get(6);
        String pipelineId = positional.get(7);
        String idempotencyKey = positional.size() > 8
                ? positional.get(8)
                : OdsPublicationOrchestrationRequest.defaultIdempotencyKey(taskId, attemptId);
        String correlationId = positional.size() > 9 ? positional.get(9) : "ods-poc-" + taskId;
        String actorId = env("ODS_PUBLICATION_ACTOR_ID", "ods-poc-orchestrator");
        String callerScope = env("ODS_PUBLICATION_CALLER_SCOPE", "ods-poc-orchestrator");

        OdsPublicationOrchestrationRequest request = new OdsPublicationOrchestrationRequest(
                taskControlBaseUrl,
                platformManagementBaseUrl,
                taskId,
                attemptId,
                fencingToken,
                acceptedEventId,
                callerScope,
                idempotencyKey,
                pipelineId,
                "v1",
                inputManifestRef,
                inputManifestDigest,
                actorId,
                correlationId,
                manifestContentDigest,
                execute
        );
        OdsPublicationOrchestrator orchestrator = new OdsPublicationOrchestrator(
                new JdkOdsPublicationApi(),
                message -> System.out.println(OdsPublicationLogSanitizer.sanitize(message))
        );
        try {
            OdsPublicationOrchestrationResult result = orchestrator.run(request);
            System.out.println("ods-publication-result executed=" + result.executed()
                    + " writeIntentId=" + result.writeIntentId()
                    + " publicationId=" + result.publicationId()
                    + " odsDatasetVersionId=" + result.odsDatasetVersionId());
        } catch (OdsPublicationOrchestrationException exception) {
            System.err.println(OdsPublicationLogSanitizer.sanitize(
                    "ods-publication-failed step=" + exception.step()
                            + " type=" + exception.failureType()
                            + " message=" + exception.getMessage()));
            System.exit(1);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void printUsage() {
        System.out.println("""
                Usage: ods-publication-orchestrate [--execute] <taskId> <attemptId> <fencingToken> \\
                  <acceptedEventId> <manifestSha256> <inputManifestRef> <inputManifestDigest> \\
                  <pipelineId> [idempotencyKey] [correlationId]

                Environment:
                  TASK_CONTROL_BASE_URL (default http://127.0.0.1:8087)
                  PLATFORM_MANAGEMENT_BASE_URL (default http://127.0.0.1:8083)
                  ODS_PUBLICATION_ACTOR_ID, ODS_PUBLICATION_CALLER_SCOPE

                Default is dry-run. Pass --execute only after explicit operational authorization.
                """);
    }
}