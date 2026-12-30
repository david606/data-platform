package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 本地 Manifest 的生成和不可变写入。
 * 只负责 manifest.json 与 localmanifest:// 引用，不写物理输出。
 * 物理引擎、Storage Profile 和成员契约由调用方指定，本类不选择存储。
 */
final class LocalWorkerManifestWriter {

    static final String MANIFEST_FILE = "manifest.json";

    private static final String STORAGE_ENGINE_PATTERN = "[A-Z][A-Z0-9_]{0,63}";
    private static final String STORAGE_PROFILE_ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9._:-]{0,127}";

    private static final String LEGACY_SCHEMA_DIGEST = sha256Hex(
            "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8)
    );

    private final Path rootDirectory;
    private final ObjectMapper mapper;

    LocalWorkerManifestWriter(Path rootDirectory, ObjectMapper mapper) {
        this.rootDirectory = Objects.requireNonNull(rootDirectory, "rootDirectory");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    WrittenManifest writeManifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize,
            String storageEngine,
            String storageProfileId
    ) throws IOException {
        return writeManifest(
                attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, contentDigest, byteSize, storageEngine, storageProfileId,
                "output.json", "worker-output", LEGACY_SCHEMA_DIGEST, null);
    }

    /**
     * Worker Output v2 Manifest：携带 v2 Schema Digest，并以 rowCount 记录 rows 数组长度。
     * 调用方必须已通过 {@link WorkerOutputContentContract} 校验，并传入其计算的 byteSize、contentDigest 和 rowCount。
     * v1 的 {@link #writeManifest(Path, String, String, long, Long, String, String, long, String, String)}
     * 保持不变，仅用于历史不透明输出的兼容。
     */
    WrittenManifest writeWorkerOutputV2Manifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String physicalLocator,
            WorkerOutputContentContract.Decoded content,
            String storageEngine,
            String storageProfileId
    ) throws IOException {
        return writeManifest(
                attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, content.contentDigest(), content.byteSize(), storageEngine, storageProfileId,
                "output.json", "worker-output", PocReadModel.workerOutputSchemaDigestV2(), content.rowCount());
    }

    /**
     * ODS Order 使用独立逻辑对象和行级证据；不复用旧 worker-output 的 Schema Digest。
     */
    WrittenManifest writeOdsOrderManifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize
    ) throws IOException {
        return writeManifest(
                attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, contentDigest, byteSize, "DORIS", OdsOrderPocRow.STORAGE_PROFILE_ID,
                OdsOrderPocRow.TABLE, OdsOrderPocRow.LOGICAL_OBJECT_ID,
                OdsOrderPocRow.schemaDigest(), 1L);
    }

    /**
     * 任意「Claim 行输出类型」的 Manifest 写入入口。
     *
     * <p>与 {@link #writeOdsOrderManifest} 语义完全相同，区别只是全部物理身份由调用方按
     * {@code ClaimOutputSchema} 提供。新增输出类型复用本方法，无需在平台内新增写 Manifest 的分支。</p>
     */
    WrittenManifest writeClaimRowManifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize,
            String storageEngine,
            String storageProfileId,
            String objectKey,
            String logicalObjectId,
            String schemaDigest
    ) throws IOException {
        return writeClaimRowManifest(
                attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, contentDigest, byteSize, storageEngine, storageProfileId,
                objectKey, logicalObjectId, schemaDigest, 1L);
    }

    /**
     * 与单行入口相同，但允许 Manifest {@code rowCount} 等于该 Claim 实际物理行数。
     *
     * <p>既有单行输出继续走无 {@code rowCount} 参数的重载，行为保持为 1。
     * 多行批次必须传入实际行数，且必须 ≥ 1。</p>
     */
    WrittenManifest writeClaimRowManifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize,
            String storageEngine,
            String storageProfileId,
            String objectKey,
            String logicalObjectId,
            String schemaDigest,
            long rowCount
    ) throws IOException {
        if (rowCount < 1L) {
            throw new IllegalArgumentException("CLAIM_ROW_MANIFEST_ROW_COUNT_INVALID");
        }
        return writeManifest(
                attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, contentDigest, byteSize, storageEngine, storageProfileId,
                objectKey, logicalObjectId, schemaDigest, rowCount);
    }

    private WrittenManifest writeManifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize,
            String storageEngine,
            String storageProfileId,
            String objectKey,
            String logicalObjectId,
            String schemaDigest,
            Long rowCount
    ) throws IOException {
        validateStorageIdentity(storageEngine, storageProfileId);
        String namespace = taskId + "/" + attemptId + "/" + fencingToken
                + (claimGeneration == null ? "" : "/" + claimGeneration);
        String manifestRef = "localmanifest://" + namespace + "/" + MANIFEST_FILE;
        byte[] manifestBytes = serializeManifest(
                manifestId(taskId, attemptId, fencingToken, claimGeneration),
                taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, contentDigest, byteSize,
                storageEngine, storageProfileId, objectKey, logicalObjectId, schemaDigest, rowCount
        );
        writeImmutable(attemptDirectory.resolve(MANIFEST_FILE), manifestBytes);
        return new WrittenManifest(manifestRef, sha256Hex(manifestBytes));
    }

    Path attemptDirectory(String taskId, String attemptId, long fencingToken, Long claimGeneration) {
        Path directory = rootDirectory.resolve(taskId).resolve(attemptId).resolve(Long.toString(fencingToken));
        if (claimGeneration != null) {
            directory = directory.resolve(claimGeneration.toString());
        }
        return directory.normalize();
    }

    void ensureDirectory(Path directory) {
        try {
            Path normalized = directory.toAbsolutePath().normalize();
            if (!normalized.startsWith(rootDirectory)) {
                throw new LocalWorkerOutputWriter.OutputStorageException(
                        "Worker output path escaped configured root");
            }
            Path current = rootDirectory;
            for (Path segment : rootDirectory.relativize(normalized)) {
                current = current.resolve(segment);
                try {
                    Files.createDirectory(current);
                } catch (FileAlreadyExistsException ignored) {
                    // 已存在时仍检查真实类型，不能沿符号链接创建子目录。
                }
                if (Files.isSymbolicLink(current)
                        || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new LocalWorkerOutputWriter.OutputStorageException(
                            "Symbolic links and non-directory entries are not allowed");
                }
            }
            if (!normalized.toRealPath().startsWith(rootDirectory)) {
                throw new LocalWorkerOutputWriter.OutputStorageException(
                        "Worker output directory is not within configured root");
            }
        } catch (IOException exception) {
            throw new LocalWorkerOutputWriter.OutputStorageException(
                    "Cannot create Worker output directory", exception);
        }
    }

    void writeImmutable(Path target, byte[] content) throws IOException {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            verifyExisting(target, content);
            return;
        }

        Path temporary = Files.createTempFile(target.getParent(), ".worker-output-", ".pending");
        try {
            Files.write(temporary, content, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.createLink(target, temporary);
            } catch (FileAlreadyExistsException exception) {
                verifyExisting(target, content);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String manifestId(
            String taskId, String attemptId, long fencingToken, Long claimGeneration
    ) {
        String identity = taskId + "\n" + attemptId + "\n" + fencingToken
                + (claimGeneration == null ? "" : "\n" + claimGeneration);
        return sha256Hex(identity.getBytes(StandardCharsets.UTF_8)).substring(0, 32);
    }

    private static void validateStorageIdentity(String storageEngine, String storageProfileId) {
        if (storageEngine == null || storageEngine.isEmpty()
                || !storageEngine.matches(STORAGE_ENGINE_PATTERN)) {
            throw new IllegalArgumentException("storageEngine must be a canonical uppercase identifier");
        }
        if (storageProfileId == null || storageProfileId.isEmpty()
                || !storageProfileId.matches(STORAGE_PROFILE_ID_PATTERN)) {
            throw new IllegalArgumentException("storageProfileId must be a valid profile identifier");
        }
    }

    private byte[] serializeManifest(
            String manifestId,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize,
            String storageEngine,
            String storageProfileId,
            String objectKey,
            String logicalObjectId,
            String schemaDigest,
            Long rowCount
    ) {
        Map<String, Object> member = new LinkedHashMap<>();
        member.put("objectKey", objectKey);
        member.put("logicalObjectId", logicalObjectId);
        member.put("objectKind", "OBJECT");
        member.put("storageEngine", storageEngine);
        member.put("storageProfileId", storageProfileId);
        member.put("physicalLocator", physicalLocator);
        member.put("physicalObjectVersion", "sha256:" + contentDigest);
        member.put("schemaDigest", schemaDigest);
        member.put("contentDigest", contentDigest);
        if (rowCount != null) {
            member.put("rowCount", rowCount);
        }
        member.put("byteSize", byteSize);

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("manifestId", manifestId);
        manifest.put("manifestVersion", "2");
        manifest.put("taskId", taskId);
        manifest.put("attemptId", attemptId);
        manifest.put("fencingToken", fencingToken);
        if (claimGeneration != null) {
            manifest.put("claimGeneration", claimGeneration);
        }
        manifest.put("members", List.of(member));
        try {
            return mapper.writeValueAsBytes(manifest);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("OUTPUT_MANIFEST_SERIALIZATION_FAILED", exception);
        }
    }

    private static void verifyExisting(Path target, byte[] expected) throws IOException {
        if (Files.isSymbolicLink(target)
                || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || !MessageDigest.isEqual(Files.readAllBytes(target), expected)) {
            throw new LocalWorkerOutputWriter.OutputConflictException(
                    "Immutable Worker output already exists with different content");
        }
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    record WrittenManifest(String manifestRef, String manifestDigest) {
    }
}
