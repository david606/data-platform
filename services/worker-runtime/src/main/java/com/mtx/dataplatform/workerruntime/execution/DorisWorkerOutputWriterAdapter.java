package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/**
 * <pre>
 * Doris Worker 输出适配器。
 * 用途：按 Claim 身份编排 Doris 原文、MySQL 内容登记、条件 INSERT 和本地 Manifest。
 * 1. 顺序固定为：Doris SELECT、MySQL 登记、仅在无记录时 INSERT、最后写本地 Manifest。
 * 2. 登记方法返回时其独立事务已提交。之后才允许 INSERT。两边不放入同一个事务。
 * 3. Doris 已有不同内容时立即拒绝，不登记、不 INSERT、不写 Manifest。
 * 4. 查询或 INSERT 失败原样抛出。已提交的登记和已写入的 Doris 行不回滚。
 * 5. Manifest 使用 DORIS 引擎并指向 doris:// 物理对象。不写本地 output.json。
 * 6. 本类不是 Spring Bean，不接入结果提交链路。
 * </pre>
 */
public class DorisWorkerOutputWriterAdapter implements WorkerOutputWriter {

    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;
    private static final String STORAGE_ENGINE = "DORIS";
    private static final String STORAGE_PROFILE_ID = "doris-poc-events-v1";
    private static final String LOCATOR_PREFIX = "doris://data_platform_poc/poc_events/";

    private final DorisWorkerOutputWriter dorisWriter;
    private final WorkerOutputRegistrationRepository registrationRepository;
    private final LocalWorkerManifestWriter manifestWriter;

    public DorisWorkerOutputWriterAdapter(
            DorisWorkerOutputWriter dorisWriter,
            WorkerOutputRegistrationRepository registrationRepository,
            LocalWorkerManifestWriter manifestWriter
    ) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.registrationRepository = Objects.requireNonNull(registrationRepository, "registrationRepository");
        this.manifestWriter = Objects.requireNonNull(manifestWriter, "manifestWriter");
    }

    /**
     * 持久化一次 Claim 的 Doris 输出，并返回指向本地 Manifest 的现有输出事实。
     * 相同内容可以重试；不同内容由已有 Doris 原文或登记冲突拒绝。
     */
    @Override
    public WorkerOutputWriter.OutputArtifact persistForClaim(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String outputContent
    ) {
        if (outputContent == null) {
            throw new IllegalArgumentException("outputContent must not be null for SUCCEEDED execution");
        }
        byte[] outputBytes = outputContent.getBytes(StandardCharsets.UTF_8);
        if (outputBytes.length == 0 || outputBytes.length > MAX_OUTPUT_BYTES) {
            throw new IllegalArgumentException("outputContent size must be between 1 byte and 10 MiB");
        }

        DorisWorkerOutputWriter.OutputRead existing = dorisWriter.readOutputContent(
                taskId, attemptId, fencingToken, claimGeneration);
        if (existing.present() && !outputContent.equals(existing.outputContent())) {
            throw new LocalWorkerOutputWriter.OutputConflictException(
                    "Doris output already exists with different content");
        }

        // 返回即表示登记事务已提交。Doris 已有相同原文时也不能跳过。
        registrationRepository.register(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        if (!existing.present()) {
            dorisWriter.write(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        }

        String contentDigest = LocalWorkerOutputWriter.sha256Hex(outputBytes);
        String resultDigest = LocalWorkerOutputWriter.workerResultDigest(
                taskId, attemptId, fencingToken, claimGeneration, contentDigest);
        Path attemptDirectory = manifestWriter.attemptDirectory(
                taskId, attemptId, fencingToken, claimGeneration);
        manifestWriter.ensureDirectory(attemptDirectory);
        try {
            LocalWorkerManifestWriter.WrittenManifest manifest = manifestWriter.writeManifest(
                    attemptDirectory,
                    taskId,
                    attemptId,
                    fencingToken,
                    claimGeneration,
                    physicalLocator(taskId, attemptId, fencingToken, claimGeneration),
                    contentDigest,
                    outputBytes.length,
                    STORAGE_ENGINE,
                    STORAGE_PROFILE_ID
            );
            return new WorkerOutputWriter.OutputArtifact(
                    manifest.manifestRef(), resultDigest, manifest.manifestDigest());
        } catch (IOException exception) {
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Cannot persist immutable Worker output", exception);
        }
    }

    private static String physicalLocator(
            String taskId, String attemptId, long fencingToken, long claimGeneration
    ) {
        return LOCATOR_PREFIX + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
    }
}
