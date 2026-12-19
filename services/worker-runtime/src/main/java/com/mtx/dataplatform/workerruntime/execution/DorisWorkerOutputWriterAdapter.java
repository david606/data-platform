package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Claim-aware Doris 输出适配器。
 *
 * <p>worker-output 仍写入 poc_events，并在登记和 INSERT 之前通过 Worker Output v2 共享内容契约；
 * ODS_ORDER_POC_V1 则写入独立的 ods_order_poc。
 * 两条路径共用 Claim 身份、MySQL 不可变内容登记、写后读取确认和 Manifest v2，
 * 但各自使用独立的物理 Schema、Locator 与内容摘要口径。</p>
 *
 * <p>MySQL 登记事务必须先于 Doris INSERT 独立提交。Doris 通信异常后仍执行读取确认；
 * 只有确认到恰好一条且内容完全一致的物理记录，才允许写 Manifest。</p>
 */
public class DorisWorkerOutputWriterAdapter implements WorkerOutputWriter {

    private static final Logger log = LoggerFactory.getLogger(DorisWorkerOutputWriterAdapter.class);
    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;
    private static final String STORAGE_ENGINE = "DORIS";
    private static final String LEGACY_STORAGE_PROFILE_ID = "doris-poc-events-v1";
    private static final String LEGACY_LOCATOR_PREFIX = "doris://data_platform_poc/poc_events/";
    private static final String ODS_LOCATOR_PREFIX = "doris://data_platform_poc/ods_order_poc/";

    private final DorisWorkerOutputWriter dorisWriter;
    private final DorisOdsOrderWriter odsOrderWriter;
    private final WorkerOutputRegistrationRepository registrationRepository;
    private final LocalWorkerManifestWriter manifestWriter;
    private final ObjectMapper mapper;

    /** 兼容既有 poc_events 单测与调用点。 */
    public DorisWorkerOutputWriterAdapter(
            DorisWorkerOutputWriter dorisWriter,
            WorkerOutputRegistrationRepository registrationRepository,
            LocalWorkerManifestWriter manifestWriter
    ) {
        this(dorisWriter, null, registrationRepository, manifestWriter, new ObjectMapper());
    }

    public DorisWorkerOutputWriterAdapter(
            DorisWorkerOutputWriter dorisWriter,
            DorisOdsOrderWriter odsOrderWriter,
            WorkerOutputRegistrationRepository registrationRepository,
            LocalWorkerManifestWriter manifestWriter,
            ObjectMapper mapper
    ) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.odsOrderWriter = odsOrderWriter;
        this.registrationRepository = Objects.requireNonNull(registrationRepository, "registrationRepository");
        this.manifestWriter = Objects.requireNonNull(manifestWriter, "manifestWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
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

        OdsOrderPocRow odsOrder = parseOdsOrder(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        if (odsOrder != null) {
            if (odsOrderWriter == null) {
                throw new IllegalStateException("DORIS_ODS_ORDER_WRITER_NOT_CONFIGURED");
            }
            return persistOdsOrder(taskId, attemptId, fencingToken, claimGeneration, outputContent, odsOrder);
        }
        return persistLegacyOutput(taskId, attemptId, fencingToken, claimGeneration, outputContent);
    }

    private WorkerOutputWriter.OutputArtifact persistLegacyOutput(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            String outputContent) {
        // Worker Output v2：登记、Doris INSERT 和 Manifest 之前先通过共享契约；失败时没有任何副作用。
        WorkerOutputContentContract.Decoded content = WorkerOutputContentContract.decode(outputContent);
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

    private WorkerOutputWriter.OutputArtifact persistOdsOrder(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            String outputContent, OdsOrderPocRow row) {
        DorisOdsOrderWriter.ReadResult existing = odsOrderWriter.read(
                taskId, attemptId, fencingToken, claimGeneration);
        if (existing.present() && !row.equals(existing.row())) {
            throw new LocalWorkerOutputWriter.OutputConflictException(
                    "Doris ODS Order row already exists with different content");
        }

        // 登记的是完整 Worker 输出契约字节；物理摘要则针对规范化 ODS 行计算。
        registrationRepository.register(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        if (!existing.present()) {
            insertAndConfirmOdsOrder(row);
        }

        byte[] canonicalRow = row.canonicalBytes();
        String contentDigest = row.contentDigest();
        // Result Digest 继续绑定 Executor 输出契约字节；Manifest Content Digest 绑定 Doris 物理行。
        String outputDigest = LocalWorkerOutputWriter.sha256Hex(outputContent.getBytes(StandardCharsets.UTF_8));
        String resultDigest = LocalWorkerOutputWriter.workerResultDigest(
                taskId, attemptId, fencingToken, claimGeneration, outputDigest);
        Path attemptDirectory = manifestWriter.attemptDirectory(
                taskId, attemptId, fencingToken, claimGeneration);
        manifestWriter.ensureDirectory(attemptDirectory);
        try {
            LocalWorkerManifestWriter.WrittenManifest manifest = manifestWriter.writeOdsOrderManifest(
                    attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                    odsOrderPhysicalLocator(taskId, attemptId, fencingToken, claimGeneration),
                    contentDigest, canonicalRow.length);
            return new WorkerOutputWriter.OutputArtifact(
                    manifest.manifestRef(), resultDigest, manifest.manifestDigest());
        } catch (IOException exception) {
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Cannot persist immutable ODS Order Manifest", exception);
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

    private void insertAndConfirmOdsOrder(OdsOrderPocRow row) {
        RuntimeException insertFailure = null;
        try {
            odsOrderWriter.write(row);
        } catch (RuntimeException exception) {
            insertFailure = exception;
        }

        final DorisOdsOrderWriter.ReadResult confirmed;
        try {
            confirmed = odsOrderWriter.read(
                    row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration());
        } catch (DorisOdsOrderWriter.AmbiguousOdsOrderException ambiguous) {
            if (insertFailure != null) ambiguous.addSuppressed(insertFailure);
            throw ambiguous;
        } catch (RuntimeException readFailure) {
            if (insertFailure != null) {
                insertFailure.addSuppressed(readFailure);
                throw insertFailure;
            }
            throw readFailure;
        }
        if (confirmed.present() && row.equals(confirmed.row())) {
            if (insertFailure != null) {
                log.warn("Doris ODS INSERT reported failure but read-back confirmed the row: taskId={}, attemptId={}",
                        row.taskId(), row.attemptId(), insertFailure);
            }
            return;
        }
        if (!confirmed.present()) {
            if (insertFailure != null) throw insertFailure;
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Doris ODS INSERT returned but the physical row was not confirmed");
        }
        LocalWorkerOutputWriter.OutputConflictException conflict =
                new LocalWorkerOutputWriter.OutputConflictException(
                        "Doris ODS physical read-back differs from this Claim output");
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

    private OdsOrderPocRow parseOdsOrder(
            String taskId, String attemptId, long fencingToken, long claimGeneration, String outputContent) {
        final JsonNode root;
        try {
            root = mapper.readTree(outputContent);
        } catch (IOException exception) {
            return null;
        }
        if (root == null || !root.isObject() || !root.has("output_type")) {
            return null; // 无版本标识的既有 POC 输出继续走兼容路径。
        }
        if (!OdsOrderPocRow.OUTPUT_TYPE.equals(text(root, "output_type"))) {
            throw new IllegalArgumentException("UNSUPPORTED_WORKER_OUTPUT_TYPE");
        }
        if (root.size() != 2) {
            throw new IllegalArgumentException("ODS_ORDER_OUTPUT_SCHEMA_INVALID");
        }
        JsonNode rows = root.get("rows");
        if (rows == null || !rows.isArray() || rows.size() != 1 || !rows.get(0).isObject()) {
            throw new IllegalArgumentException("ODS_ORDER_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW");
        }
        JsonNode row = rows.get(0);
        if (row.size() != 5) {
            throw new IllegalArgumentException("ODS_ORDER_OUTPUT_ROW_SCHEMA_INVALID");
        }
        return new OdsOrderPocRow(
                taskId, attemptId, fencingToken, claimGeneration,
                requiredText(row, "order_id"),
                requiredText(row, "input_ref"),
                requiredText(row, "input_version"),
                requiredText(row, "input_content_type"),
                requiredText(row, "raw_payload_sha256"));
    }

    private static String text(JsonNode object, String field) {
        JsonNode value = object.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private static String requiredText(JsonNode object, String field) {
        String value = text(object, field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("ODS_ORDER_" + field.toUpperCase() + "_REQUIRED");
        }
        return value;
    }

    private static String legacyPhysicalLocator(
            String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return LEGACY_LOCATOR_PREFIX + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
    }

    private static String odsOrderPhysicalLocator(
            String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return ODS_LOCATOR_PREFIX + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
    }
}
