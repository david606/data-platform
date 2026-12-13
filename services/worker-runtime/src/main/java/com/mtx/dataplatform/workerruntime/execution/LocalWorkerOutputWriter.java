package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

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
 * <pre>
 * Worker 本地不可变输出写入器
 * 用途：把模拟执行输出和 Manifest V2 正文写入 Worker 与 Publication Control 共享的受控目录。
 * 1. 新 Claim 输出引用由 Task/Attempt/Fencing Token/Claim Generation 确定，不接受调用方指定路径或 URL。
 * 2. 旧版 persist 仅供现有非 Runner 联调入口兼容；Runner 必须使用 persistForClaim。
 * 3. 输出对象先于 Manifest 持久化；两个文件均采用只创建、不覆盖语义，相同内容可幂等重试。
 * 3. Manifest 摘要针对最终写入的原始 JSON bytes 计算；Worker Result Digest 独立描述执行结果。
 * 4. 目录树拒绝符号链接和根目录逃逸；本组件不访问数据库、不发布 Dataset。
 * 5. 当前只生成一个 OBJECT 类型的模拟输出成员，后续真实 Executor 可复用相同写入边界。
 * </pre>
 */
@Component
public class LocalWorkerOutputWriter implements WorkerOutputWriter {

    private static final String SAFE_SEGMENT = "[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}";
    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;
    private static final String OUTPUT_FILE = "output.json";
    private static final String MANIFEST_FILE = "manifest.json";
    private static final String SCHEMA_DIGEST = sha256Hex(
            "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8)
    );

    private final Path rootDirectory;
    private final ObjectMapper mapper;

    /**
     * <pre>
     * 初始化 Worker 受控输出根目录
     * 用途：固定真实根目录并确保服务启动时输出目录可用。
     * </pre>
     */
    public LocalWorkerOutputWriter(
            @Value("${worker-runtime.output.root:/var/lib/data-platform/worker-output}") String root,
            ObjectMapper mapper
    ) {
        Objects.requireNonNull(root, "worker output root must not be null");
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null");
        try {
            Path configuredRoot = Path.of(root).toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            this.rootDirectory = configuredRoot.toRealPath();
            if (!Files.isDirectory(this.rootDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Worker output root must be a directory");
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot initialize Worker output root", exception);
        }
    }

    /**
     * <pre>
     * 持久化一次成功执行的输出对象和 Manifest
     * 用途：根据执行身份生成固定路径，先保存对象，再保存描述该对象的 Manifest V2。
     * 1. 同一身份和相同输出内容返回相同引用及摘要；不同内容不得覆盖已有 Attempt 输出。
     * 2. 文件创建采用同目录临时文件与硬链接发布，避免读取方观察到半写入文件。
     * 3. 若对象文件已存在而 Manifest 尚未创建，重试可补齐 Manifest；反向覆盖不允许。
     * </pre>
     */
    public OutputArtifact persist(String taskId, String attemptId, long fencingToken, String outputContent) {
        return persistInternal(taskId, attemptId, fencingToken, null, outputContent);
    }

    /**
     * <pre>
     * 持久化带 Worker Claim Generation 隔离的执行输出
     * 用途：为同一 Task Attempt 的每次 Worker Claim 建立独立、不可覆盖的输出命名空间。
     * Claim Generation 是 Worker 本地领取代次，不替代 Task Control Fencing Token；
     * 本方法只负责物理隔离，是否仍持有 Claim 必须由结果提交事务再次核验。
     * </pre>
     */
    @Override
    public OutputArtifact persistForClaim(
            String taskId, String attemptId, long fencingToken, long claimGeneration, String outputContent
    ) {
        if (claimGeneration < 1) {
            throw new IllegalArgumentException("claimGeneration must be positive");
        }
        return persistInternal(taskId, attemptId, fencingToken, claimGeneration, outputContent);
    }

    private OutputArtifact persistInternal(
            String taskId, String attemptId, long fencingToken, Long claimGeneration, String outputContent
    ) {
        validateIdentity(taskId, attemptId, fencingToken);
        if (outputContent == null) {
            throw new IllegalArgumentException("outputContent must not be null for SUCCEEDED execution");
        }

        byte[] outputBytes = outputContent.getBytes(StandardCharsets.UTF_8);
        if (outputBytes.length == 0 || outputBytes.length > MAX_OUTPUT_BYTES) {
            throw new IllegalArgumentException("outputContent size must be between 1 byte and 10 MiB");
        }

        String contentDigest = sha256Hex(outputBytes);
        String namespace = taskId + "/" + attemptId + "/" + fencingToken
                + (claimGeneration == null ? "" : "/" + claimGeneration);
        String manifestRef = "localmanifest://" + namespace + "/" + MANIFEST_FILE;
        String physicalLocator = "localobject://" + namespace + "/objects/" + OUTPUT_FILE;
        String identity = taskId + "\n" + attemptId + "\n" + fencingToken
                + (claimGeneration == null ? "" : "\n" + claimGeneration);
        String manifestId = sha256Hex(identity.getBytes(StandardCharsets.UTF_8)).substring(0, 32);
        String workerResultDigest = sha256Hex((
                "worker-execution-result/v1\n" + identity + "\nSUCCEEDED\n" + contentDigest
        ).getBytes(StandardCharsets.UTF_8));

        Path attemptDirectory = rootDirectory.resolve(taskId).resolve(attemptId)
                .resolve(Long.toString(fencingToken));
        if (claimGeneration != null) {
            attemptDirectory = attemptDirectory.resolve(Long.toString(claimGeneration));
        }
        attemptDirectory = attemptDirectory.normalize();
        ensureDirectory(attemptDirectory);
        Path objectDirectory = attemptDirectory.resolve("objects");
        ensureDirectory(objectDirectory);
        Path outputFile = objectDirectory.resolve(OUTPUT_FILE);
        Path manifestFile = attemptDirectory.resolve(MANIFEST_FILE);

        try {
            writeImmutable(outputFile, outputBytes);
            byte[] manifestBytes = serializeManifest(
                    manifestId, taskId, attemptId, fencingToken, claimGeneration,
                    physicalLocator, contentDigest, outputBytes.length
            );
            writeImmutable(manifestFile, manifestBytes);
            return new OutputArtifact(manifestRef, workerResultDigest, sha256Hex(manifestBytes));
        } catch (IOException exception) {
            throw new OutputStorageException("Cannot persist immutable Worker output", exception);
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
            long byteSize
    ) {
        Map<String, Object> member = new LinkedHashMap<>();
        member.put("objectKey", OUTPUT_FILE);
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

    /**
     * <pre>
     * 在固定根目录内创建并校验 Attempt 目录
     * 用途：创建目录后逐级拒绝符号链接，并确认规范化路径仍位于受控根目录。
     * </pre>
     */
    private void ensureDirectory(Path directory) {
        try {
            Path normalized = directory.toAbsolutePath().normalize();
            if (!normalized.startsWith(rootDirectory)) {
                throw new OutputStorageException("Worker output path escaped configured root");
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
                    throw new OutputStorageException("Symbolic links and non-directory entries are not allowed");
                }
            }
            if (!normalized.toRealPath().startsWith(rootDirectory)) {
                throw new OutputStorageException("Worker output directory is not within configured root");
            }
        } catch (IOException exception) {
            throw new OutputStorageException("Cannot create Worker output directory", exception);
        }
    }

    /**
     * <pre>
     * 只创建不可变文件
     * 用途：通过同目录临时文件和硬链接原子发布文件；目标已存在时只允许字节完全相同。
     * </pre>
     */
    private void writeImmutable(Path target, byte[] content) throws IOException {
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

    private void verifyExisting(Path target, byte[] expected) throws IOException {
        if (Files.isSymbolicLink(target)
                || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || !MessageDigest.isEqual(Files.readAllBytes(target), expected)) {
            throw new OutputConflictException("Immutable Worker output already exists with different content");
        }
    }

    private static void validateIdentity(String taskId, String attemptId, long fencingToken) {
        if (taskId == null || !taskId.matches(SAFE_SEGMENT)
                || attemptId == null || !attemptId.matches(SAFE_SEGMENT)
                || fencingToken <= 0) {
            throw new IllegalArgumentException("Task/Attempt/Fencing Token is not a valid output namespace");
        }
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static class OutputConflictException extends RuntimeException {
        public OutputConflictException(String message) {
            super(message);
        }
    }

    public static class OutputStorageException extends RuntimeException {
        public OutputStorageException(String message) {
            super(message);
        }

        public OutputStorageException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
