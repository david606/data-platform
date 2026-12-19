package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 本地文件查询适配器
 *
 * <p>用途：读取 Worker 输出的 JSON 行文件，使查询端消费与 Manifest 验证相同的物理对象。
 * 仅允许部署显式启用的 LOCAL_FILE Storage Profile；locator 只能在固定根目录内解析，
 * 并且必须与 Manifest 中的内容摘要和字节数一致。实际过滤、排序、分页和结果上限复用
 * MockPhysicalReader 的逻辑，避免为 POC 再复制一套查询语义。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "platform.data-service",
        name = "local-file-reader-enabled",
        havingValue = "true"
)
public final class LocalFilePhysicalReader implements RoutedPhysicalReader {

    private static final String STORAGE_PROFILE_ID = "local-worker-output-v1";
    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;
    private final Path rootDirectory;
    private final ObjectMapper mapper;

    public LocalFilePhysicalReader(
            @Value("${platform.data-service.local-file-root:/var/lib/data-platform/worker-output}") String root,
            ObjectMapper mapper
    ) {
        Objects.requireNonNull(root, "root must not be null");
        this.mapper = Objects.requireNonNull(mapper, "mapper must not be null");
        try {
            Path configuredRoot = Path.of(root).toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            this.rootDirectory = configuredRoot.toRealPath();
            if (!Files.isDirectory(this.rootDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Local-file root must be a directory");
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot initialize local-file query root", exception);
        }
    }

    @Override
    public String storageEngine() {
        return "LOCAL_FILE";
    }

    @Override
    public String storageProfileId() {
        return STORAGE_PROFILE_ID;
    }

    @Override
    public PhysicalReadResult read(
            QueryPlanner.LogicalQueryPlan plan,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(cancellationContext, "cancellationContext");
        ensureActive(deadline, cancellationContext);

        java.util.LinkedHashMap<String, List<Map<String, Object>>> rowsByLocator = new java.util.LinkedHashMap<>();
        for (QueryPlanner.PhysicalMember member : plan.members()) {
            ensureActive(deadline, cancellationContext);
            byte[] bytes = readVerifiedObject(member);
            rowsByLocator.put(member.physicalLocator(), decodeRows(member, bytes));
        }
        ensureActive(deadline, cancellationContext);
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private List<Map<String, Object>> decodeRows(QueryPlanner.PhysicalMember member, byte[] bytes) {
        // 按 Schema Digest 分派：v2 使用共享严格内容契约；其余保持 v1 历史输出的读取语义。
        if (member.schemaDigest() != null
                && member.schemaDigest().equalsIgnoreCase(PocReadModel.workerOutputSchemaDigestV2())) {
            final WorkerOutputContentContract.Decoded decoded;
            try {
                decoded = WorkerOutputContentContract.decode(bytes);
            } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
                throw new QueryExecutionService.ReaderContractViolationException(exception.code());
            }
            if (member.rowCount() == null || member.rowCount() != decoded.rowCount()) {
                throw new QueryExecutionService.ReaderContractViolationException(
                        "WORKER_OUTPUT_ROW_COUNT_MISMATCH");
            }
            return List.copyOf(decoded.rows());
        }
        // v1 历史输出只有恰好符合 {"rows":[object...]} 才可查询；不透明内容明确失败，不返回空结果。
        try {
            JsonNode document = mapper.readTree(bytes);
            JsonNode rowsNode = document == null || !document.isObject() ? null : document.get("rows");
            if (rowsNode == null || !rowsNode.isArray()) {
                throw notQueryable();
            }
            for (JsonNode row : rowsNode) {
                if (!row.isObject()) {
                    throw notQueryable();
                }
            }
            return mapper.convertValue(rowsNode, new TypeReference<List<Map<String, Object>>>() { });
        } catch (IOException | IllegalArgumentException exception) {
            throw notQueryable();
        }
    }

    private static QueryExecutionService.ReaderContractViolationException notQueryable() {
        return new QueryExecutionService.ReaderContractViolationException(
                WorkerOutputContentContract.V1_CONTENT_NOT_QUERYABLE);
    }

    private byte[] readVerifiedObject(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())) {
            throw new IllegalArgumentException("LOCAL_FILE_READER_SUPPORTS_OBJECT_MEMBERS_ONLY");
        }
        Path file = resolve(member.physicalLocator());
        try {
            rejectSymbolicLinks(file);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("LOCAL_FILE_OUTPUT_NOT_FOUND");
            }
            long size = Files.size(file);
            if (size < 1 || size > MAX_OUTPUT_BYTES) {
                throw new IllegalArgumentException("LOCAL_FILE_OUTPUT_SIZE_INVALID");
            }
            byte[] bytes = Files.readAllBytes(file);
            String digest = sha256(bytes);
            if (member.contentDigest() != null && !member.contentDigest().equalsIgnoreCase(digest)) {
                throw new IllegalArgumentException("LOCAL_FILE_CONTENT_DIGEST_MISMATCH");
            }
            if (member.byteSize() != null && member.byteSize() != bytes.length) {
                throw new IllegalArgumentException("LOCAL_FILE_BYTE_SIZE_MISMATCH");
            }
            if (member.physicalObjectVersion() != null
                    && !member.physicalObjectVersion().equals("sha256:" + digest)) {
                throw new IllegalArgumentException("LOCAL_FILE_OBJECT_VERSION_MISMATCH");
            }
            return bytes;
        } catch (IOException | SecurityException exception) {
            throw new IllegalStateException("LOCAL_FILE_OUTPUT_READ_FAILED", exception);
        }
    }

    private Path resolve(String locator) {
        URI uri;
        try {
            uri = URI.create(locator);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID", exception);
        }
        if (!"localobject".equals(uri.getScheme())
                || uri.getRawAuthority() == null
                || !uri.getRawAuthority().matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")
                || uri.getRawUserInfo() != null || uri.getPort() != -1
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID");
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.contains("%") || !rawPath.startsWith("/")) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID");
        }
        String[] parts = rawPath.substring(1).split("/", -1);
        if (parts.length != 4 && parts.length != 5) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID");
        }
        for (String part : parts) {
            if (!part.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")) {
                throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID");
            }
        }
        if (!parts[0].matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")
                || !parts[1].matches("[1-9][0-9]{0,18}")
                || (parts.length == 5 && !parts[2].matches("[1-9][0-9]{0,18}"))) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID");
        }
        int objectsIndex = parts.length - 2;
        if (!"objects".equals(parts[objectsIndex]) || !"output.json".equals(parts[objectsIndex + 1])) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_INVALID");
        }
        Path candidate = rootDirectory.resolve(uri.getRawAuthority()).resolve(parts[0]).resolve(parts[1]);
        if (parts.length == 5) candidate = candidate.resolve(parts[2]);
        candidate = candidate.resolve("objects").resolve("output.json").normalize();
        if (!candidate.startsWith(rootDirectory)) {
            throw new IllegalArgumentException("LOCAL_FILE_LOCATOR_OUTSIDE_ROOT");
        }
        return candidate;
    }

    private void rejectSymbolicLinks(Path file) throws IOException {
        Path current = rootDirectory;
        for (Path segment : rootDirectory.relativize(file)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic links are not allowed in local output tree");
            }
        }
        if (!file.toRealPath(LinkOption.NOFOLLOW_LINKS).startsWith(rootDirectory)) {
            throw new IOException("Local output escaped configured root");
        }
    }

    private static void ensureActive(
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        if (cancellationContext.isCancellationRequested()) {
            throw new QueryExecutionService.QueryExecutionCancelledException(cancellationContext.reason());
        }
        if (deadline.isExpired()) {
            cancellationContext.cancel(com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationReason.EXECUTION_TIMEOUT);
            throw new QueryExecutionService.QueryExecutionTimeoutException();
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
