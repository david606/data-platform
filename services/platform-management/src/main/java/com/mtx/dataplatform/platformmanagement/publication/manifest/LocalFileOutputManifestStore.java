package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * <pre>
 * 本地受控 Manifest 与物理对象定位适配器
 * 用途：为本地开发和联调提供受 Attempt 命名空间隔离的文件读取实现。
 * 1. 只接受 localmanifest:// 和 localobject:// 两种内部引用，不解析任意 file/http URL。
 * 2. 路径由固定根目录和 Task/Attempt/Fencing Token 组成，拒绝路径穿越、编码路径和符号链接。
 * 3. Manifest 读取返回原始 bytes；文件缺失与读取故障分别映射为明确异常。
 * 4. 本实现不写文件、不访问数据库、不计算业务 Manifest 摘要，也不改变发布状态。
 * 5. 该适配器用于本地开发联调；生产对象存储可在不改变端口契约的前提下替换。
 * </pre>
 */
@Component
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class LocalFileOutputManifestStore
        implements OutputManifestResolver, AttemptPhysicalLocatorValidator, PhysicalOutputVerifier {

    private static final String MANIFEST_SCHEME = "localmanifest";
    private static final String OBJECT_SCHEME = "localobject";
    private static final String MANIFEST_FILE_NAME = "manifest.json";
    private static final String SAFE_SEGMENT = "[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}";
    private static final String POSITIVE_INTEGER = "[1-9][0-9]{0,18}";

    private final Path rootDirectory;

    /**
     * <pre>
     * 初始化受控存储根目录
     * 用途：将配置路径固定为真实目录，避免后续请求以相对路径或未解析路径为基准。
     * </pre>
     */
    public LocalFileOutputManifestStore(
            @Value("${platform.publication.manifest-registration.local.root:/var/lib/data-platform/worker-output}")
            String rootDirectory
    ) {
        Objects.requireNonNull(rootDirectory, "rootDirectory must not be null");
        try {
            Path configuredRoot = Path.of(rootDirectory).toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            this.rootDirectory = configuredRoot.toRealPath();
            if (!Files.isDirectory(this.rootDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Manifest root must be a directory");
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot initialize local Manifest root directory", exception);
        }
    }

    /**
     * <pre>
     * 读取 Manifest 原始正文
     * 用途：根据固定引用定位 manifest.json，并返回原始字节及文件版本元数据。
     * 1. 只有明确的 NoSuchFileException 表示引用不存在；权限、I/O 和路径安全问题均视为读取故障。
     * 2. 读取前后核对文件属性，避免文件在读取过程中被替换或修改。
     * 3. 不对正文做 JSON 解析或重新序列化，摘要由 Manifest Registration Service 计算。
     * </pre>
     */
    @Override
    public ResolvedOutputManifest resolve(String manifestRef) {
        final ParsedLocation location;
        try {
            location = parseLocation(manifestRef, MANIFEST_SCHEME, true);
        } catch (IllegalArgumentException exception) {
            throw new ManifestReferenceInvalidException(manifestRef, exception);
        }

        Path file = resolvePath(location, List.of(MANIFEST_FILE_NAME));
        final BasicFileAttributes before;
        try {
            rejectSymbolicLinks(file);
            before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException exception) {
            throw new ManifestNotFoundException(manifestRef);
        } catch (IOException | SecurityException exception) {
            throw new ManifestReadException("Cannot safely inspect local Manifest", exception);
        }

        try {
            if (!before.isRegularFile()) {
                throw new IOException("Manifest path is not a regular file");
            }
            byte[] content = Files.readAllBytes(file);
            BasicFileAttributes after = Files.readAttributes(
                    file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS
            );
            if (!sameFileVersion(before, after) || content.length != after.size()) {
                throw new IOException("Manifest file changed while it was being read");
            }
            return new ResolvedOutputManifest(content, versionOf(after), location.claimGeneration());
        } catch (IOException | SecurityException exception) {
            throw new ManifestReadException("Cannot safely read local Manifest", exception);
        }
    }

    /**
     * <pre>
     * 验证本地物理输出对象
     * 用途：在受控根目录内真实读取对象，并核验当前模拟输出格式能够提供的物理证据。
     * 1. 复用 Manifest locator 的同一解析与路径安全规则，绑定 Task/Attempt/Fencing Token/Claim Generation。
     * 2. 对文件执行前后属性核对，计算实际 SHA-256，并校验对象版本、Content Digest 和 Byte Size。
     * 3. 首期本地 Worker 只声明固定模拟 Schema 指纹；其他 Schema 必须由专用适配器/Schema Catalog 验证。
     * 4. 本地文件不包含可证明的行数元数据；Manifest 声明 rowCount 时返回 INDETERMINATE，不猜测。
     * </pre>
     */
    @Override
    public VerificationResult verify(VerificationRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        OutputManifest.Member member = request.member();
        final ParsedLocation location;
        try {
            location = parseLocation(member.physicalLocator(), OBJECT_SCHEME, false);
        } catch (RuntimeException exception) {
            return VerificationResult.mismatch("PHYSICAL_LOCATOR_INVALID", null, null, null, null, null);
        }
        if (!request.taskId().equals(location.taskId())
                || !request.attemptId().equals(location.attemptId())
                || request.fencingToken() != location.fencingToken()
                || !Objects.equals(request.claimGeneration(), location.claimGeneration())) {
            return VerificationResult.mismatch("EXECUTION_IDENTITY_MISMATCH", null, null, null, null, null);
        }
        Path file;
        try {
            file = resolvePath(location, List.of());
            rejectSymbolicLinks(file);
        } catch (IOException | RuntimeException exception) {
            return VerificationResult.mismatch("PHYSICAL_LOCATOR_UNSAFE", null, null, null, null, null);
        }
        try {
            BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile()) {
                return VerificationResult.indeterminate("PHYSICAL_OBJECT_NOT_REGULAR_FILE");
            }
            byte[] content = Files.readAllBytes(file);
            BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!sameFileVersion(before, after) || content.length != after.size()) {
                return VerificationResult.indeterminate("PHYSICAL_OBJECT_CHANGED_DURING_READ");
            }
            String contentDigest = sha256Hex(content);
            String objectVersion = "sha256:" + contentDigest;
            Long byteSize = (long) content.length;
            if (!member.physicalObjectVersion().equals(objectVersion)) {
                return VerificationResult.mismatch("PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, null, contentDigest, null, byteSize);
            }
            if (member.contentDigest() != null && !member.contentDigest().equalsIgnoreCase(contentDigest)) {
                return VerificationResult.mismatch("CONTENT_DIGEST_MISMATCH", objectVersion, null, contentDigest, null, byteSize);
            }
            if (member.byteSize() != null && !member.byteSize().equals(byteSize)) {
                return VerificationResult.mismatch("BYTE_SIZE_MISMATCH", objectVersion, null, contentDigest, null, byteSize);
            }
            String schemaDigest = sha256Hex("worker-runtime-simulation-output/v1");
            if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
                return VerificationResult.mismatch("SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH", objectVersion, schemaDigest, contentDigest, null, byteSize);
            }
            if (member.rowCount() != null) {
                return VerificationResult.indeterminate("ROW_COUNT_NOT_AVAILABLE_FOR_OPAQUE_LOCAL_FILE");
            }
            return VerificationResult.verified(objectVersion, schemaDigest, contentDigest, null, byteSize);
        } catch (NoSuchFileException exception) {
            return VerificationResult.notFound("PHYSICAL_OBJECT_NOT_FOUND");
        } catch (IOException | SecurityException exception) {
            return VerificationResult.indeterminate("PHYSICAL_OBJECT_READ_UNAVAILABLE");
        }
    }
    /**
     * <pre>
     * 校验物理对象定位符及 Attempt 归属
     * 用途：只接受当前 Task、Attempt、Fencing Token 命名空间内的 localobject 定位符。
     * 该方法只校验定位符结构，不检查对象是否存在，也不执行物理对象读取。
     * </pre>
     */
    @Override
    public boolean isAllowedForAttempt(
            String physicalLocator,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    ) {
        if (taskId == null || attemptId == null || fencingToken <= 0) {
            return false;
        }
        try {
            ParsedLocation location = parseLocation(physicalLocator, OBJECT_SCHEME, false);
            return taskId.equals(location.taskId())
                    && attemptId.equals(location.attemptId())
                    && fencingToken == location.fencingToken()
                    && Objects.equals(claimGeneration, location.claimGeneration());
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private ParsedLocation parseLocation(String reference, String expectedScheme, boolean manifest) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Reference must not be blank");
        }

        URI uri = URI.create(reference);
        if (!expectedScheme.equals(uri.getScheme())
                || uri.getRawAuthority() == null
                || !uri.getRawAuthority().matches(SAFE_SEGMENT)
                || uri.getRawUserInfo() != null
                || uri.getPort() != -1
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Reference authority or URI components are not allowed");
        }

        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/") || rawPath.endsWith("/") || rawPath.contains("%")) {
            throw new IllegalArgumentException("Reference path is not canonical");
        }

        String[] segments = rawPath.substring(1).split("/", -1);
        if (segments.length < 3) {
            throw new IllegalArgumentException("Reference path has too few segments");
        }
        for (String segment : segments) {
            if (!segment.matches(SAFE_SEGMENT)) {
                throw new IllegalArgumentException("Reference contains an unsafe path segment");
            }
        }

        String attemptId = segments[0];
        if (!segments[1].matches(POSITIVE_INTEGER)) {
            throw new IllegalArgumentException("Reference fencing token must be a positive integer");
        }
        long token;
        try {
            token = Long.parseLong(segments[1]);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Reference fencing token is out of range", exception);
        }

        List<String> objectSegments = List.of(segments).subList(2, segments.length);
        Long claimGeneration = null;
        if (manifest) {
            // Runner 输出引用包含 Claim Generation；兼容早期不带代次的本地引用。
            if (objectSegments.size() == 2
                    && objectSegments.get(0).matches(POSITIVE_INTEGER)
                    && MANIFEST_FILE_NAME.equals(objectSegments.get(1))) {
                try {
                    claimGeneration = Long.parseLong(objectSegments.get(0));
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("Manifest claim generation is out of range", exception);
                }
            } else if (objectSegments.size() != 1
                    || !MANIFEST_FILE_NAME.equals(objectSegments.getFirst())) {
                throw new IllegalArgumentException("Manifest reference must end with [claimGeneration/]manifest.json");
            }
            objectSegments = List.of();
        } else {
            if (objectSegments.isEmpty()) {
                throw new IllegalArgumentException("Physical object reference must identify an object path");
            }
            // 新版 Worker 对象路径为 <claimGeneration>/objects/<file>；
            // 旧版路径直接从 objects/ 开始。仅在后续段明确为 objects 时识别代次，
            // 避免把旧版业务对象名恰好为数字的首段误判成 Claim Generation。
            if (objectSegments.size() >= 2
                    && objectSegments.get(0).matches(POSITIVE_INTEGER)
                    && "objects".equals(objectSegments.get(1))) {
                try {
                    claimGeneration = Long.parseLong(objectSegments.get(0));
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("Physical object claim generation is out of range", exception);
                }
                objectSegments = objectSegments.subList(1, objectSegments.size());
            }
        }

        return new ParsedLocation(uri.getRawAuthority(), attemptId, token, claimGeneration, objectSegments);
    }

    private Path resolvePath(ParsedLocation location, List<String> suffix) {
        Path candidate = rootDirectory
                .resolve(location.taskId())
                .resolve(location.attemptId())
                .resolve(Long.toString(location.fencingToken()));
        if (location.claimGeneration() != null) {
            candidate = candidate.resolve(Long.toString(location.claimGeneration()));
        }
        for (String segment : location.objectSegments()) {
            candidate = candidate.resolve(segment);
        }
        for (String segment : suffix) {
            candidate = candidate.resolve(segment);
        }
        candidate = candidate.normalize();
        if (!candidate.startsWith(rootDirectory)) {
            throw new IllegalArgumentException("Resolved path escaped the configured root");
        }
        return candidate;
    }

    /**
     * <pre>
     * 拒绝目录树中的符号链接
     * 用途：避免受控根目录内部的链接将读取路径重定向到 Attempt 命名空间之外。
     * </pre>
     */
    private void rejectSymbolicLinks(Path candidate) throws IOException {
        Path current = rootDirectory;
        for (Path segment : rootDirectory.relativize(candidate)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic links are not allowed in the local output tree");
            }
        }
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            Path realPath = candidate.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (!realPath.startsWith(rootDirectory)) {
                throw new IOException("Resolved file escaped the configured root");
            }
        }
    }

    private boolean sameFileVersion(BasicFileAttributes before, BasicFileAttributes after) {
        return before.size() == after.size()
                && before.lastModifiedTime().equals(after.lastModifiedTime())
                && Objects.equals(before.fileKey(), after.fileKey());
    }

    private String versionOf(BasicFileAttributes attributes) {
        String fileKey = attributes.fileKey() == null ? "unavailable" : attributes.fileKey().toString();
        return "localfs:v1:"
                + attributes.size() + ":"
                + attributes.lastModifiedTime().toMillis() + ":"
                + sha256Hex(fileKey);
    }

    private String sha256Hex(String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record ParsedLocation(
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            List<String> objectSegments
    ) {
    }
}
