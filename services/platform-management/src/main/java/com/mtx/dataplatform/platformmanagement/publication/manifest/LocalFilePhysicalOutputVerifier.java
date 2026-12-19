package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.mtx.dataplatform.contracts.poc.PocReadModel;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * <pre>
 * 本地物理输出验证适配器
 * 用途：在 Worker 与 Platform Management 共享的受控本地目录内读取物理对象并验证 Manifest 证据。
 * 1. 独立于 Manifest Resolver Bean，避免一个接口的测试替身替换多接口存储组件。
 * 2. 只接受 localobject:// 引用，并绑定 Task/Attempt/Fencing Token/Claim Generation。
 * 3. 对读取前后文件属性做核对，计算 SHA-256，并核验对象版本、Content Digest 和 Byte Size。
 * 4. 首期只识别本地模拟 Worker 的固定 Schema 指纹；未知 Schema 和无法证明的 Row Count 不会被放行。
 * 5. 不访问控制面数据库、不修改发布状态；依赖读取故障返回 INDETERMINATE。
 * </pre>
 */
@Component
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class LocalFilePhysicalOutputVerifier implements PhysicalOutputVerifier {

    private static final String OBJECT_SCHEME = "localobject";
    private static final String SAFE_SEGMENT = "[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}";
    private static final String POSITIVE_INTEGER = "[1-9][0-9]{0,18}";

    private final Path rootDirectory;

    public LocalFilePhysicalOutputVerifier(
            @Value("${platform.publication.manifest-registration.local.root:/var/lib/data-platform/worker-output}")
            String rootDirectory
    ) {
        Objects.requireNonNull(rootDirectory, "rootDirectory must not be null");
        try {
            Path configuredRoot = Path.of(rootDirectory).toAbsolutePath().normalize();
            Files.createDirectories(configuredRoot);
            this.rootDirectory = configuredRoot.toRealPath();
            if (!Files.isDirectory(this.rootDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Physical output root must be a directory");
            }
        } catch (IOException | RuntimeException exception) {
            throw new IllegalStateException("Cannot initialize local physical output verifier", exception);
        }
    }

    @Override
    public VerificationResult verify(VerificationRequest request) {
        return verify(request, false);
    }

    @Override
    public VerificationResult verifyWorkerOutputV2(VerificationRequest request) {
        return verify(request, true);
    }

    private VerificationResult verify(VerificationRequest request, boolean workerOutputV2) {
        Objects.requireNonNull(request, "request must not be null");
        OutputManifest.Member member = request.member();
        final ParsedLocation location;
        try {
            location = parseLocation(member.physicalLocator());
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
            file = resolvePath(location);
            rejectSymbolicLinks(file);
        } catch (IOException | RuntimeException exception) {
            return VerificationResult.mismatch("PHYSICAL_LOCATOR_UNSAFE", null, null, null, null, null);
        }

        try {
            BasicFileAttributes before = Files.readAttributes(
                    file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS
            );
            if (!before.isRegularFile()) {
                return VerificationResult.indeterminate("PHYSICAL_OBJECT_NOT_REGULAR_FILE");
            }
            byte[] content = Files.readAllBytes(file);
            BasicFileAttributes after = Files.readAttributes(
                    file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS
            );
            if (!sameFileVersion(before, after) || content.length != after.size()) {
                return VerificationResult.indeterminate("PHYSICAL_OBJECT_CHANGED_DURING_READ");
            }

            String contentDigest = sha256Hex(content);
            String objectVersion = "sha256:" + contentDigest;
            Long byteSize = (long) content.length;
            if (!member.physicalObjectVersion().equals(objectVersion)) {
                return VerificationResult.mismatch(
                        "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, null, contentDigest, null, byteSize
                );
            }
            if (member.contentDigest() != null && !member.contentDigest().equalsIgnoreCase(contentDigest)) {
                return VerificationResult.mismatch(
                        "CONTENT_DIGEST_MISMATCH", objectVersion, null, contentDigest, null, byteSize
                );
            }
            if (member.byteSize() != null && !member.byteSize().equals(byteSize)) {
                return VerificationResult.mismatch(
                        "BYTE_SIZE_MISMATCH", objectVersion, null, contentDigest, null, byteSize
                );
            }

            String schemaDigest = workerOutputV2
                    ? PocReadModel.workerOutputSchemaDigestV2()
                    : sha256Hex("worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8));
            if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
                return VerificationResult.mismatch(
                        "SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH", objectVersion,
                        schemaDigest, contentDigest, null, byteSize
                );
            }
            if (workerOutputV2) {
                return WorkerOutputV2Verification.verifyContent(
                        member, content, objectVersion, schemaDigest, contentDigest, byteSize);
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

    private ParsedLocation parseLocation(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Physical locator must not be blank");
        }
        URI uri = URI.create(reference);
        if (!OBJECT_SCHEME.equals(uri.getScheme())
                || uri.getRawAuthority() == null
                || !uri.getRawAuthority().matches(SAFE_SEGMENT)
                || uri.getRawUserInfo() != null
                || uri.getPort() != -1
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Physical locator URI components are not allowed");
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/") || rawPath.endsWith("/") || rawPath.contains("%")) {
            throw new IllegalArgumentException("Physical locator path is not canonical");
        }
        String[] segments = rawPath.substring(1).split("/", -1);
        if (segments.length < 3) {
            throw new IllegalArgumentException("Physical locator path has too few segments");
        }
        for (String segment : segments) {
            if (!segment.matches(SAFE_SEGMENT)) {
                throw new IllegalArgumentException("Physical locator contains an unsafe segment");
            }
        }
        if (!segments[1].matches(POSITIVE_INTEGER)) {
            throw new IllegalArgumentException("Fencing token must be positive");
        }
        long fencingToken = Long.parseLong(segments[1]);
        List<String> objectSegments = new ArrayList<>(List.of(segments).subList(2, segments.length));
        Long claimGeneration = null;
        if (objectSegments.size() >= 2
                && objectSegments.getFirst().matches(POSITIVE_INTEGER)
                && "objects".equals(objectSegments.get(1))) {
            claimGeneration = Long.parseLong(objectSegments.removeFirst());
        }
        return new ParsedLocation(uri.getRawAuthority(), segments[0], fencingToken, claimGeneration, objectSegments);
    }

    private Path resolvePath(ParsedLocation location) {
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
        candidate = candidate.normalize();
        if (!candidate.startsWith(rootDirectory)) {
            throw new IllegalArgumentException("Physical object escaped configured root");
        }
        return candidate;
    }

    private void rejectSymbolicLinks(Path candidate) throws IOException {
        Path current = rootDirectory;
        for (Path segment : rootDirectory.relativize(candidate)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic links are not allowed in local output tree");
            }
        }
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            if (!candidate.toRealPath(LinkOption.NOFOLLOW_LINKS).startsWith(rootDirectory)) {
                throw new IOException("Physical object escaped configured root");
            }
        }
    }

    private boolean sameFileVersion(BasicFileAttributes before, BasicFileAttributes after) {
        return before.size() == after.size()
                && before.lastModifiedTime().equals(after.lastModifiedTime())
                && Objects.equals(before.fileKey(), after.fileKey());
    }

    private String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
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
    ) { }
}
