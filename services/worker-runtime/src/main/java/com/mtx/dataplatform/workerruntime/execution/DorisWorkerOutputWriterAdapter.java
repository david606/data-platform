package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/**
 * <pre>
 * Doris Worker 输出适配器。
 * 用途：按 Claim 身份编排 Doris 原文、MySQL 内容登记、条件 INSERT、写后读取确认和本地 Manifest。
 * 1. 顺序固定为：Doris SELECT、MySQL 登记、仅在无记录时 INSERT、写后读取确认、最后写本地 Manifest。
 * 2. 登记方法返回时其独立事务已提交。之后才允许 INSERT。两边不放入同一个事务。
 * 3. Doris 初始查询已有不同内容时立即拒绝，不登记、不 INSERT、不写 Manifest。
 * 4. Doris 初始查询已有相同原文时不 INSERT。该次读取已经确认原文，随后仍登记并写 Manifest。
 * 5. 只有按完整四字段身份读到恰好一行，且 output_content 与本次原始输入完全相同，才允许写 Manifest。
 * 6. INSERT 正常返回后必须重新读取。确认失败时不写 Manifest。
 * 7. INSERT 抛出异常后仍必须重新读取，不能把该异常直接当成物理写入失败。
 *    读到相同原文则确认成功并写 Manifest；读到 0 行则传播原始 INSERT 异常；
 *    读到不同原文则抛出物理输出冲突，并把原始 INSERT 异常作为 suppressed exception；
 *    读到多行时按 AmbiguousOutputException 处理；读取本身失败时传播原始 INSERT 异常，
 *    并把读取异常作为 suppressed exception。
 * 8. 已提交的登记不回滚。Manifest 使用 DORIS 引擎并指向 doris:// 物理对象。不写本地 output.json。
 * 9. 本类不是 Spring Bean，不接入结果提交链路。
 * </pre>
 */
public class DorisWorkerOutputWriterAdapter implements WorkerOutputWriter {

    private static final Logger log = LoggerFactory.getLogger(DorisWorkerOutputWriterAdapter.class);
    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;
    private static final String STORAGE_ENGINE = "DORIS";
    private static final String STORAGE_PROFILE_ID = "doris-poc-events-v1";
    private static final String LOCATOR_PREFIX = "doris://data_platform_poc/poc_events/";
    private static final String READ_BACK_CONFLICT = "Doris physical read-back content differs from this output";
    private static final String READ_BACK_MISSING = "Doris insert returned but the physical row was not confirmed";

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
     * 相同内容可以重试；不同内容由已有 Doris 原文或写后读取确认拒绝。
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
            insertAndConfirm(taskId, attemptId, fencingToken, claimGeneration, outputContent);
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

    /**
     * INSERT 之后按四字段身份重新读取。通信异常不能代替物理确认。
     * 只有恰好一行且原文完全相同才返回；否则抛出异常，调用方不得写 Manifest。
     */
    private void insertAndConfirm(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String outputContent
    ) {
        RuntimeException insertFailure = null;
        try {
            dorisWriter.write(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        } catch (RuntimeException exception) {
            insertFailure = exception;
        }
        DorisWorkerOutputWriter.OutputRead confirmed = readBackAfterInsert(
                taskId, attemptId, fencingToken, claimGeneration, insertFailure);
        if (confirmed.present() && outputContent.equals(confirmed.outputContent())) {
            if (insertFailure != null) {
                log.warn(
                        "Doris insert reported failure but read-back confirmed the same output:"
                                + " taskId={}, attemptId={}, fencingToken={}, claimGeneration={}",
                        taskId,
                        attemptId,
                        fencingToken,
                        claimGeneration,
                        insertFailure
                );
            }
            return;
        }
        if (!confirmed.present()) {
            if (insertFailure != null) {
                throw insertFailure;
            }
            throw new LocalWorkerOutputWriter.OutputStorageException(READ_BACK_MISSING);
        }
        LocalWorkerOutputWriter.OutputConflictException conflict =
                new LocalWorkerOutputWriter.OutputConflictException(READ_BACK_CONFLICT);
        if (insertFailure != null) {
            conflict.addSuppressed(insertFailure);
        }
        throw conflict;
    }

    /**
     * 多行由读取方抛出 AmbiguousOutputException，本方法不把多行伪装成单行结果。
     * INSERT 已失败时，保留原始异常，避免读取故障覆盖通信故障。
     */
    private DorisWorkerOutputWriter.OutputRead readBackAfterInsert(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            RuntimeException insertFailure
    ) {
        try {
            return dorisWriter.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
        } catch (DorisWorkerOutputWriter.AmbiguousOutputException ambiguous) {
            if (insertFailure != null) {
                ambiguous.addSuppressed(insertFailure);
            }
            throw ambiguous;
        } catch (RuntimeException readFailure) {
            if (insertFailure == null) {
                throw readFailure;
            }
            insertFailure.addSuppressed(readFailure);
            throw insertFailure;
        }
    }

    private static String physicalLocator(
            String taskId, String attemptId, long fencingToken, long claimGeneration
    ) {
        return LOCATOR_PREFIX + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
    }
}
