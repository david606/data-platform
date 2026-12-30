package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Claim-aware Doris 输出适配器。
 *
 * <p>本类只保留两条真正不同的链路，具体业务输出类型不再出现在分派代码中：</p>
 * <ol>
 *   <li><b>无类型标识的旧版输出</b>：写入 {@code poc_events}，走 Worker Output v2 共享内容契约。
 *       这是历史兼容路径，行为与改造前完全一致。</li>
 *   <li><b>声明了 {@code output_type} 的输出</b>：按 {@link WorkerOutputTypeRegistry} 查表分派到
 *       对应 {@link ClaimOutputTypeWriter}，由其负责解析、读写与物理定位。新增业务类型只需注册新
 *       Writer，不需要修改本类。</li>
 * </ol>
 *
 * <p>两条路径共用同一套不可变约束：Claim 身份、MySQL 不可变内容登记、写后读取确认和 Manifest v2。
 * MySQL 登记事务必须先于物理 INSERT 独立提交；物理通信异常后仍执行读取确认，只有确认到
 * 恰好一条且内容完全一致的记录，才允许写 Manifest。</p>
 *
 * <p>易误解行为：{@code output_type} 存在但未注册时抛 {@link
 * WorkerOutputTypeRegistry.UnsupportedOutputTypeException}，不会静默退回旧版兼容路径——
 * 否则一个写错类型名的业务输出会被当成不透明 JSON 存进 {@code poc_events}，看起来成功但读不出来。</p>
 */
public class DorisWorkerOutputWriterAdapter implements WorkerOutputWriter {

    private static final Logger log = LoggerFactory.getLogger(DorisWorkerOutputWriterAdapter.class);
    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;
    private static final String STORAGE_ENGINE = "DORIS";
    private static final String LEGACY_STORAGE_PROFILE_ID = "doris-poc-events-v1";
    private static final String LEGACY_LOCATOR_PREFIX = "doris://data_platform_poc/poc_events/";

    private final DorisWorkerOutputWriter dorisWriter;
    private final WorkerOutputTypeRegistry outputTypeRegistry;
    private final WorkerOutputRegistrationRepository registrationRepository;
    private final LocalWorkerManifestWriter manifestWriter;
    private final ObjectMapper mapper;

    public DorisWorkerOutputWriterAdapter(
            DorisWorkerOutputWriter dorisWriter,
            WorkerOutputTypeRegistry outputTypeRegistry,
            WorkerOutputRegistrationRepository registrationRepository,
            LocalWorkerManifestWriter manifestWriter,
            ObjectMapper mapper
    ) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.outputTypeRegistry = Objects.requireNonNull(outputTypeRegistry, "outputTypeRegistry");
        this.registrationRepository = Objects.requireNonNull(registrationRepository, "registrationRepository");
        this.manifestWriter = Objects.requireNonNull(manifestWriter, "manifestWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * 兼容既有调用点：只支持旧版不透明输出，不注册任何业务输出类型。
     *
     * <p>生产装配请使用带 {@link WorkerOutputTypeRegistry} 的构造器；本构造器仅用于
     * 只验证 {@code poc_events} 兼容路径的历史测试与工具。</p>
     */
    public DorisWorkerOutputWriterAdapter(
            DorisWorkerOutputWriter dorisWriter,
            WorkerOutputRegistrationRepository registrationRepository,
            LocalWorkerManifestWriter manifestWriter
    ) {
        this(dorisWriter,
                new WorkerOutputTypeRegistry(java.util.List.of()),
                registrationRepository, manifestWriter, new ObjectMapper());
    }

    /**
     * 兼容既有调用点：只额外注册 ODS Order 输出类型。
     *
     * <p>等价于用 {@code OdsOrderPocRow.SCHEMA} 构造一个只含 ODS Order 的注册表。
     * 生产装配使用 {@link WorkerOutputTypeRegistry} 构造器，以便同时支持多个输出类型。</p>
     */
    public DorisWorkerOutputWriterAdapter(
            DorisWorkerOutputWriter dorisWriter,
            com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter odsOrderWriter,
            WorkerOutputRegistrationRepository registrationRepository,
            LocalWorkerManifestWriter manifestWriter,
            ObjectMapper mapper
    ) {
        this(dorisWriter,
                new WorkerOutputTypeRegistry(odsOrderWriter == null
                        ? java.util.List.of()
                        : java.util.List.of(new com.mtx.dataplatform.workerruntime.execution.output
                                .OdsOrderOutputTypeWriter(odsOrderWriter, mapper))),
                registrationRepository, manifestWriter, mapper);
    }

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

        String outputType = ClaimOutputTypeWriter.outputTypeOf(mapper, outputContent);
        if (outputType == null) {
            // 无版本标识的既有 POC 输出继续走兼容路径。
            return persistLegacyOutput(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        }
        ClaimOutputTypeWriter writer = outputTypeRegistry.resolve(outputType);
        ClaimOutputTypeWriter.ClaimIdentity identity = new ClaimOutputTypeWriter.ClaimIdentity(
                taskId, attemptId, fencingToken, claimGeneration);
        CanonicalRow row = writer.parse(outputContent, identity);
        return persistTypedOutput(writer, identity, outputContent, row);
    }

    private WorkerOutputWriter.OutputArtifact persistLegacyOutput(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            String outputContent) {
        // Worker Output v2：登记、Doris INSERT 和 Manifest 之前先通过共享契约；失败时没有任何副作用。
        com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract.Decoded content =
                com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract.decode(outputContent);
        DorisWorkerOutputWriter.OutputRead existing = dorisWriter.readOutputContent(
                taskId, attemptId, fencingToken, claimGeneration);
        if (existing.present() && !outputContent.equals(existing.outputContent())) {
            throw new LocalWorkerOutputWriter.OutputConflictException(
                    "Doris output already exists with different content");
        }

        registrationRepository.register(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        if (!existing.present()) {
            insertAndConfirmLegacy(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        }

        String resultDigest = LocalWorkerOutputWriter.workerResultDigest(
                taskId, attemptId, fencingToken, claimGeneration, content.contentDigest());
        Path attemptDirectory = manifestWriter.attemptDirectory(
                taskId, attemptId, fencingToken, claimGeneration);
        manifestWriter.ensureDirectory(attemptDirectory);
        try {
            LocalWorkerManifestWriter.WrittenManifest manifest = manifestWriter.writeWorkerOutputV2Manifest(
                    attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                    legacyPhysicalLocator(taskId, attemptId, fencingToken, claimGeneration),
                    content, STORAGE_ENGINE, LEGACY_STORAGE_PROFILE_ID);
            return new WorkerOutputWriter.OutputArtifact(
                    manifest.manifestRef(), resultDigest, manifest.manifestDigest());
        } catch (IOException exception) {
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Cannot persist immutable Worker output", exception);
        }
    }

    private WorkerOutputWriter.OutputArtifact persistTypedOutput(
            ClaimOutputTypeWriter writer,
            ClaimOutputTypeWriter.ClaimIdentity identity,
            String outputContent,
            CanonicalRow row
    ) {
        ClaimOutputTypeWriter.ReadResult existing = writer.read(identity);
        boolean completeMatch = existing.present() && row.equals(existing.row());
        if (existing.present() && !completeMatch && !writer.resumeIncompleteClaimWrite()) {
            throw new LocalWorkerOutputWriter.OutputConflictException(
                    "Doris " + writer.schema().outputType() + " row already exists with different content");
        }

        // 登记的是完整 Worker 输出契约字节；物理摘要则针对规范化业务行计算。
        registrationRepository.register(
                identity.taskId(), identity.attemptId(),
                identity.fencingToken(), identity.claimGeneration(), outputContent);
        if (!completeMatch) {
            insertAndConfirmTyped(writer, identity, row);
        }

        // Result Digest 继续绑定 Executor 输出契约字节；Manifest Content Digest 绑定物理业务行。
        String outputDigest = LocalWorkerOutputWriter.sha256Hex(outputContent.getBytes(StandardCharsets.UTF_8));
        String resultDigest = LocalWorkerOutputWriter.workerResultDigest(
                identity.taskId(), identity.attemptId(),
                identity.fencingToken(), identity.claimGeneration(), outputDigest);
        try {
            return writer.writeManifest(
                    manifestWriter, identity, row, writer.physicalLocator(identity), resultDigest);
        } catch (IOException exception) {
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Cannot persist immutable " + writer.schema().outputType() + " Manifest", exception);
        }
    }

    private void insertAndConfirmLegacy(
            String taskId, String attemptId, long fencingToken, long claimGeneration, String outputContent) {
        RuntimeException insertFailure = null;
        try {
            dorisWriter.write(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        } catch (RuntimeException exception) {
            insertFailure = exception;
        }
        DorisWorkerOutputWriter.OutputRead confirmed = readBackLegacy(
                taskId, attemptId, fencingToken, claimGeneration, insertFailure);
        if (confirmed.present() && outputContent.equals(confirmed.outputContent())) {
            if (insertFailure != null) {
                log.warn("Doris legacy INSERT failed but read-back confirmed the same output: taskId={}, attemptId={}",
                        taskId, attemptId, insertFailure);
            }
            return;
        }
        if (!confirmed.present()) {
            if (insertFailure != null) throw insertFailure;
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Doris insert returned but the physical row was not confirmed");
        }
        LocalWorkerOutputWriter.OutputConflictException conflict =
                new LocalWorkerOutputWriter.OutputConflictException(
                        "Doris physical read-back content differs from this output");
        if (insertFailure != null) conflict.addSuppressed(insertFailure);
        throw conflict;
    }

    private void insertAndConfirmTyped(
            ClaimOutputTypeWriter writer,
            ClaimOutputTypeWriter.ClaimIdentity identity,
            CanonicalRow row
    ) {
        RuntimeException insertFailure = null;
        try {
            writer.insert(row);
        } catch (RuntimeException exception) {
            insertFailure = exception;
        }

        final ClaimOutputTypeWriter.ReadResult confirmed;
        try {
            confirmed = writer.read(identity);
        } catch (RuntimeException readFailure) {
            if (insertFailure != null) {
                insertFailure.addSuppressed(readFailure);
                throw insertFailure;
            }
            throw readFailure;
        }
        if (confirmed.present() && row.equals(confirmed.row())) {
            if (insertFailure != null) {
                log.warn("Doris {} INSERT reported failure but read-back confirmed the row: taskId={}, attemptId={}",
                        writer.schema().outputType(), identity.taskId(), identity.attemptId(), insertFailure);
            }
            return;
        }
        if (!confirmed.present()) {
            if (insertFailure != null) throw insertFailure;
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Doris " + writer.schema().outputType()
                            + " INSERT returned but the physical row was not confirmed");
        }
        LocalWorkerOutputWriter.OutputConflictException conflict =
                new LocalWorkerOutputWriter.OutputConflictException(
                        "Doris " + writer.schema().outputType()
                                + " physical read-back differs from this Claim output");
        if (insertFailure != null) conflict.addSuppressed(insertFailure);
        throw conflict;
    }

    private DorisWorkerOutputWriter.OutputRead readBackLegacy(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            RuntimeException insertFailure) {
        try {
            return dorisWriter.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
        } catch (DorisWorkerOutputWriter.AmbiguousOutputException ambiguous) {
            if (insertFailure != null) ambiguous.addSuppressed(insertFailure);
            throw ambiguous;
        } catch (RuntimeException readFailure) {
            if (insertFailure == null) throw readFailure;
            insertFailure.addSuppressed(readFailure);
            throw insertFailure;
        }
    }

    private static String legacyPhysicalLocator(
            String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return LEGACY_LOCATOR_PREFIX + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
    }
}
