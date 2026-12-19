package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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
 * 6. 内容必须符合 Worker Output v2 共享契约（严格 UTF-8、JSON rows、非空白 order_id），
 *    校验先于任何文件写入；Manifest 记录 v2 schemaDigest、rowCount、byteSize 和 contentDigest。
 * </pre>
 */
@Component
public class LocalWorkerOutputWriter implements WorkerOutputWriter {

    private static final String SAFE_SEGMENT = "[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}";
    private static final String OUTPUT_FILE = "output.json";

    private final Path rootDirectory;
    private final LocalWorkerManifestWriter manifestWriter;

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
        ObjectMapper objectMapper = Objects.requireNonNull(mapper, "mapper must not be null");
        try {
            Path configuredRoot = Path.of(root).toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            this.rootDirectory = configuredRoot.toRealPath();
            if (!Files.isDirectory(this.rootDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Worker output root must be a directory");
            }
            this.manifestWriter = new LocalWorkerManifestWriter(this.rootDirectory, objectMapper);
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

        // Worker Output v2：任何目录、对象或 Manifest 写入之前先完成共享契约校验；
        // 违反契约时抛出 WorkerOutputContentException，且没有任何持久化副作用。
        byte[] outputBytes = WorkerOutputContentContract.utf8Bytes(outputContent);
        WorkerOutputContentContract.Decoded content = WorkerOutputContentContract.decode(outputBytes);

        String contentDigest = content.contentDigest();
        String namespace = taskId + "/" + attemptId + "/" + fencingToken
                + (claimGeneration == null ? "" : "/" + claimGeneration);
        String physicalLocator = "localobject://" + namespace + "/objects/" + OUTPUT_FILE;
        String resultDigest = workerResultDigest(
                taskId, attemptId, fencingToken, claimGeneration, contentDigest);

        Path attemptDirectory = manifestWriter.attemptDirectory(
                taskId, attemptId, fencingToken, claimGeneration);
        manifestWriter.ensureDirectory(attemptDirectory);
        Path objectDirectory = attemptDirectory.resolve("objects");
        manifestWriter.ensureDirectory(objectDirectory);
        Path outputFile = objectDirectory.resolve(OUTPUT_FILE);

        try {
            manifestWriter.writeImmutable(outputFile, outputBytes);
            LocalWorkerManifestWriter.WrittenManifest manifest = manifestWriter.writeWorkerOutputV2Manifest(
                    attemptDirectory, taskId, attemptId, fencingToken, claimGeneration,
                    physicalLocator, content, "LOCAL_FILE", "local-worker-output-v1"
            );
            return new OutputArtifact(manifest.manifestRef(), resultDigest, manifest.manifestDigest());
        } catch (IOException exception) {
            throw new OutputStorageException("Cannot persist immutable Worker output", exception);
        }
    }

    private static void validateIdentity(String taskId, String attemptId, long fencingToken) {
        if (taskId == null || !taskId.matches(SAFE_SEGMENT)
                || attemptId == null || !attemptId.matches(SAFE_SEGMENT)
                || fencingToken <= 0) {
            throw new IllegalArgumentException("Task/Attempt/Fencing Token is not a valid output namespace");
        }
    }

    /**
     * 成功结果摘要。身份按换行拼接，Claim Generation 为空时不追加该段。
     * Doris 适配器必须调用这里，避免另写一套摘要。
     */
    static String workerResultDigest(
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String contentDigest) {

        String identity = taskId + "\n" + attemptId + "\n" + fencingToken + (claimGeneration == null ? "" : "\n" + claimGeneration);
        return sha256Hex(("worker-execution-result/v1\n" + identity + "\nSUCCEEDED\n" + contentDigest).getBytes(StandardCharsets.UTF_8));
    }

    static String sha256Hex(byte[] content) {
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
