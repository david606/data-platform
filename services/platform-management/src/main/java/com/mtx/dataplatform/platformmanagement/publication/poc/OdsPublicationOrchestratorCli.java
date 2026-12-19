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
        OdsPublicationCliPositionalArgs cliArgs;
        try {
            cliArgs = OdsPublicationCliPositionalArgs.parse(positional);
        } catch (OdsPublicationCliPositionalArgs.CliArgumentException | NumberFormatException exception) {
            printUsage();
            System.exit(2);
            return;
        }
        String taskControlBaseUrl = env("TASK_CONTROL_BASE_URL", "http://127.0.0.1:8087");
        String platformManagementBaseUrl = env("PLATFORM_MANAGEMENT_BASE_URL", "http://127.0.0.1:8083");
        String actorId = env("ODS_PUBLICATION_ACTOR_ID", "ods-poc-orchestrator");
        String callerScope = env("ODS_PUBLICATION_CALLER_SCOPE", "ods-poc-orchestrator");

        OdsPublicationOrchestrationRequest request = new OdsPublicationOrchestrationRequest(
                taskControlBaseUrl,
                platformManagementBaseUrl,
                cliArgs.taskId(),
                cliArgs.attemptId(),
                cliArgs.fencingToken(),
                cliArgs.acceptedEventId(),
                callerScope,
                cliArgs.idempotencyKey(),
                cliArgs.pipelineId(),
                "v1",
                cliArgs.inputManifestRef(),
                cliArgs.inputManifestDigest(),
                actorId,
                cliArgs.correlationId(),
                cliArgs.manifestContentDigest(),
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