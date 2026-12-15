package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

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
 * 只负责 manifest.json 与 localmanifest:// 引用，不写 output.json，也不选择 Doris。
 * 字段顺序和摘要沿用原来的 Manifest v2 字节。
 */
final class LocalWorkerManifestWriter {

    static final String MANIFEST_FILE = "manifest.json";

    private static final String SCHEMA_DIGEST = sha256Hex(
            "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8)
    );

    private final Path rootDirectory;
    private final ObjectMapper mapper;

    LocalWorkerManifestWriter(Path rootDirectory, ObjectMapper mapper) {
        this.rootDirectory = Objects.requireNonNull(rootDirectory, "rootDirectory");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /**
     * 把已经确定的物理对象描述写成 Manifest。
     * 相同字节可以重试；已有文件内容不同则拒绝覆盖。
     */
    WrittenManifest writeManifest(
            Path attemptDirectory,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize
    ) throws IOException {
        String namespace = taskId + "/" + attemptId + "/" + fencingToken
                + (claimGeneration == null ? "" : "/" + claimGeneration);
        String manifestRef = "localmanifest://" + namespace + "/" + MANIFEST_FILE;
        byte[] manifestBytes = serializeManifest(
                manifestId(taskId, attemptId, fencingToken, claimGeneration),
                taskId, attemptId, fencingToken, claimGeneration,
                physicalLocator, contentDigest, byteSize
        );
        writeImmutable(attemptDirectory.resolve(MANIFEST_FILE), manifestBytes);
        return new WrittenManifest(manifestRef, sha256Hex(manifestBytes));
    }

    /**
     * 在固定根目录内创建并校验 Attempt 目录。
     * 创建后逐级拒绝符号链接，并确认路径仍位于受控根目录。
     */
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
                    // 目录已存在时继续检查其真实类型；绝不沿符号链接创建子目录。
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

    /**
     * 只创建不可变文件。
     * 通过同目录临时文件和硬链接发布；目标已存在时只允许字节完全相同。
     */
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

    private byte[] serializeManifest(
            String manifestId,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String physicalLocator,
            String contentDigest,
            long byteSize
    ) {
        Map<String, Object> member = new LinkedHashMap<>();
        member.put("objectKey", "output.json");
        member.put("logicalObjectId", "worker-output");
        member.put("objectKind", "OBJECT");
        // V2 将物理引擎与部署内 Storage Profile 写入成员快照，供验证和查询路由使用。
        member.put("storageEngine", "LOCAL_FILE");
        member.put("storageProfileId", "local-worker-output-v1");
        member.put("physicalLocator", physicalLocator);
        member.put("physicalObjectVersion", "sha256:" + contentDigest);
        member.put("schemaDigest", SCHEMA_DIGEST);
        member.put("contentDigest", contentDigest);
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
