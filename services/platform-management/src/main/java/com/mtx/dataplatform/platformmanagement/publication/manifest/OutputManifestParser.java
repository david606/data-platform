package com.mtx.dataplatform.platformmanagement.publication.manifest;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * <pre>
 * Output Manifest V1 正文解析器
 * 用途：把 Resolver 返回的原始 JSON bytes 解析为经过结构、字段、身份和隔离校验的不可变模型。
 * 1. 不计算 Manifest 正文 SHA-256；摘要必须由调用方对 Resolver 原始 bytes 计算。
 * 2. 只接受 TABLE、PARTITION、OBJECT 三种 V1 objectKind，不把 Doris 物理规则写入通用解析器。
 * 3. 每个 physicalLocator 必须经显式注入的策略校验受控协议及 Attempt 命名空间归属。
 * 4. 不访问数据库、不调用 Task Control、不读取物理对象，也不推进发布状态。
 * 5. 不提供无策略构造方式；缺少隔离校验策略时解析器无法创建，确保失败关闭。
 * </pre>
 */
public final class OutputManifestParser {

    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    private static final String DIGEST_PATTERN = "[0-9a-fA-F]{64}";
    private static final String LEGACY_MANIFEST_VERSION = "1";
    private static final String SUPPORTED_MANIFEST_VERSION = "2";

    private final AttemptPhysicalLocatorValidator physicalLocatorValidator;

    /**
     * <pre>
     * 构造 Output Manifest 解析器
     * 用途：强制注入具体物理定位隔离策略，避免未验证的 locator 进入发布控制流程。
     * </pre>
     */
    public OutputManifestParser(AttemptPhysicalLocatorValidator physicalLocatorValidator) {
        this.physicalLocatorValidator = Objects.requireNonNull(
                physicalLocatorValidator, "physicalLocatorValidator must be configured"
        );
    }

    /**
     * <pre>
     * 解析并校验 Output Manifest V1 正文
     * 用途：依据固定的 Task/Attempt 身份校验正文并返回结构化 Manifest。
     * 1. 使用严格 UTF-8 解码和重复 JSON 字段检测，避免解析歧义。
     * 2. 必填字段、数据库字段长度、ASCII 存储约束和摘要格式在进入持久化前校验。
     * 3. objectKey 在同一 Manifest 内必须唯一；计数和大小只接受非负整数。
     * 4. 物理定位策略拒绝不受控协议、任意 URL 和不属于当前 Attempt 的对象。
     * </pre>
     */
    public OutputManifest parse(byte[] rawContent, ExpectedIdentity expectedIdentity) {
        Objects.requireNonNull(expectedIdentity, "expectedIdentity must not be null");
        if (rawContent == null || rawContent.length == 0) {
            throw invalid("Manifest body must not be empty");
        }

        JsonNode root;
        try {
            String json = decodeUtf8(rawContent);
            root = OBJECT_MAPPER.readTree(json);
        } catch (Exception exception) {
            if (exception instanceof OutputManifestParseException parseException) {
                throw parseException;
            }
            throw new OutputManifestParseException("Manifest body is not valid UTF-8 JSON", exception);
        }

        if (root == null || !root.isObject()) {
            throw invalid("Manifest root must be a JSON object");
        }

        String manifestId = requiredText(root, "manifestId", 64);
        String manifestVersion = requiredText(root, "manifestVersion", 128);
        if (!LEGACY_MANIFEST_VERSION.equals(manifestVersion)
                && !SUPPORTED_MANIFEST_VERSION.equals(manifestVersion)) {
            throw invalid("Unsupported manifestVersion: " + manifestVersion);
        }
        // 与 Worker 登记和 Doris 物理身份对齐。只放宽这两个字段，摘要和其他 Manifest 字段仍用原上限。
        String taskId = requiredText(root, "taskId", 128);
        String attemptId = requiredText(root, "attemptId", 128);
        long fencingToken = requiredNonNegativeLong(root, "fencingToken", false);
        Long claimGeneration = optionalPositiveLong(root, "claimGeneration");

        if (fencingToken == 0) {
            throw invalid("fencingToken must be positive");
        }
        if (!expectedIdentity.matches(taskId, attemptId, fencingToken, claimGeneration)) {
            throw new OutputManifestIdentityMismatchException(
                    "Manifest task/attempt/fencingToken does not match the fixed Write Intent identity"
            );
        }

        JsonNode membersNode = root.get("members");
        if (membersNode == null || !membersNode.isArray() || membersNode.isEmpty()) {
            throw invalid("members must be a non-empty array");
        }

        List<OutputManifest.Member> members = new ArrayList<>(membersNode.size());
        Set<String> objectKeys = new HashSet<>();
        for (JsonNode memberNode : membersNode) {
            if (memberNode == null || !memberNode.isObject()) {
                throw invalid("Each Manifest member must be a JSON object");
            }

            String objectKey = requiredText(memberNode, "objectKey", 256);
            if (!objectKeys.add(objectKey)) {
                throw invalid("Duplicate objectKey in Manifest: " + objectKey);
            }

            String logicalObjectId = requiredText(memberNode, "logicalObjectId", 128);
            OutputManifest.ObjectKind objectKind = parseObjectKind(requiredText(memberNode, "objectKind", 32));
            String physicalLocator = requiredText(memberNode, "physicalLocator", 768);
            String physicalObjectVersion = requiredText(memberNode, "physicalObjectVersion", 256);
            String schemaDigest = requiredDigest(memberNode, "schemaDigest");
            String contentDigest = optionalDigest(memberNode, "contentDigest");
            Long rowCount = optionalNonNegativeLong(memberNode, "rowCount");
            Long byteSize = optionalNonNegativeLong(memberNode, "byteSize");
            String storageEngine = null;
            String storageProfileId = null;
            if (SUPPORTED_MANIFEST_VERSION.equals(manifestVersion)) {
                storageEngine = requiredText(memberNode, "storageEngine", 64);
                storageProfileId = requiredText(memberNode, "storageProfileId", 128);
                if (!storageEngine.matches("[A-Z][A-Z0-9_]{0,63}"))
                    throw invalid("storageEngine must be a canonical uppercase identifier");
                if (!storageProfileId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
                    throw invalid("storageProfileId must be a valid profile identifier");
            }

            if (!physicalLocatorValidator.isAllowedForAttempt(
                    physicalLocator, taskId, attemptId, fencingToken, claimGeneration
            )) {
                throw new OutputManifestParseException(
                        "physicalLocator is not allowed for the fixed Attempt: " + objectKey
                );
            }

            members.add(new OutputManifest.Member(
                    objectKey,
                    logicalObjectId,
                    objectKind,
                    physicalLocator,
                    physicalObjectVersion,
                    schemaDigest,
                    contentDigest,
                    rowCount,
                    byteSize,
                    storageEngine,
                    storageProfileId
            ));
        }

        return new OutputManifest(
                manifestId, manifestVersion, taskId, attemptId, fencingToken, claimGeneration, members
        );
    }

    /**
     * <pre>
     * 严格解码 Manifest UTF-8 正文
     * 用途：拒绝非法 UTF-8 字节序列，避免替换字符改变待校验的字段内容。
     * </pre>
     */
    private String decodeUtf8(byte[] rawContent) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(rawContent))
                .toString();
    }

    /**
     * <pre>
     * 读取并校验必填文本字段
     * 用途：统一执行类型、非空、ASCII 和数据库列长度检查。
     * </pre>
     */
    private String requiredText(JsonNode object, String field, int maxLength) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual()) {
            throw invalid(field + " must be a string");
        }
        String text = value.textValue();
        if (text.isBlank()) {
            throw invalid(field + " must not be blank");
        }
        if (text.length() > maxLength) {
            throw invalid(field + " exceeds maximum length " + maxLength);
        }
        if (!StandardCharsets.US_ASCII.newEncoder().canEncode(text)) {
            throw invalid(field + " must contain ASCII characters only");
        }
        return text;
    }

    /**
     * <pre>
     * 读取并校验必填摘要字段
     * 用途：要求 SHA-256 十六进制摘要恰为 64 位，并统一为小写表示。
     * </pre>
     */
    private String requiredDigest(JsonNode object, String field) {
        String digest = requiredText(object, field, 64);
        if (!digest.matches(DIGEST_PATTERN)) {
            throw invalid(field + " must be a 64-character SHA-256 hex digest");
        }
        return digest.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * <pre>
     * 读取可选摘要字段
     * 用途：允许字段缺失或显式 null；若提供则必须是合法 SHA-256 摘要。
     * </pre>
     */
    private String optionalDigest(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return requiredDigest(object, field);
    }

    /**
     * <pre>
     * 读取必填非负整数
     * 用途：校验 fencingToken 等整数值可安全映射到 Java long。
     * </pre>
     */
    private long requiredNonNegativeLong(JsonNode object, String field, boolean allowZero) {
        JsonNode value = object.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw invalid(field + " must be an integer within the supported range");
        }
        long number = value.longValue();
        if (number < 0 || (!allowZero && number == 0)) {
            throw invalid(field + (allowZero ? " must not be negative" : " must be positive"));
        }
        return number;
    }

    /**
     * <pre>
     * 读取可选正整数 Claim Generation
     * 用途：兼容早期没有 Claim Generation 的 Manifest，同时严格拒绝零、负数、字符串及溢出值。
     * 缺失或显式 null 表示旧版无代次格式；一旦提供，必须是正整数。
     * </pre>
     */
    private Long optionalPositiveLong(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return requiredNonNegativeLong(object, field, false);
    }

    /**
     * <pre>
     * 读取可选非负整数
     * 用途：把可选 rowCount/byteSize 映射为 nullable long，并拒绝负数或溢出值。
     * </pre>
     */
    private Long optionalNonNegativeLong(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return requiredNonNegativeLong(object, field, true);
    }

    /**
     * <pre>
     * 解析 V1 objectKind
     * 用途：只接受已冻结的 TABLE、PARTITION、OBJECT 枚举值，不进行大小写或别名转换。
     * </pre>
     */
    private OutputManifest.ObjectKind parseObjectKind(String value) {
        try {
            return OutputManifest.ObjectKind.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new OutputManifestParseException("Unsupported objectKind: " + value, exception);
        }
    }

    private OutputManifestParseException invalid(String message) {
        return new OutputManifestParseException(message);
    }

    /**
     * <pre>
     * Write Intent 固定执行身份
     * 用途：提供解析时必须匹配的 taskId、attemptId、fencingToken 和 Manifest 引用 Claim Generation。
     * </pre>
     */
    public record ExpectedIdentity(
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    ) {
        public ExpectedIdentity {
            if (taskId == null || taskId.isBlank()
                    || attemptId == null || attemptId.isBlank()
                    || fencingToken <= 0
                    || (claimGeneration != null && claimGeneration < 1)) {
                throw new IllegalArgumentException("Expected execution identity is invalid");
            }
        }

        /** 兼容旧版无代次执行身份。 */
        public ExpectedIdentity(String taskId, String attemptId, long fencingToken) {
            this(taskId, attemptId, fencingToken, null);
        }

        boolean matches(
                String manifestTaskId,
                String manifestAttemptId,
                long manifestFencingToken,
                Long manifestClaimGeneration
        ) {
            return taskId.equals(manifestTaskId)
                    && attemptId.equals(manifestAttemptId)
                    && fencingToken == manifestFencingToken
                    && Objects.equals(claimGeneration, manifestClaimGeneration);
        }
    }

    /**
     * <pre>
     * Output Manifest 正文格式错误
     * 用途：表示 JSON、字段类型、长度、摘要、成员或物理定位策略校验失败。
     * </pre>
     */
    public static class OutputManifestParseException extends IllegalArgumentException {
        public OutputManifestParseException(String message) {
            super(message);
        }

        public OutputManifestParseException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * <pre>
     * Output Manifest 执行身份不匹配
     * 用途：明确区分正文格式错误与 Manifest 不属于当前 Write Intent 的身份冲突。
     * </pre>
     */
    public static final class OutputManifestIdentityMismatchException extends OutputManifestParseException {
        public OutputManifestIdentityMismatchException(String message) {
            super(message);
        }
    }
}
