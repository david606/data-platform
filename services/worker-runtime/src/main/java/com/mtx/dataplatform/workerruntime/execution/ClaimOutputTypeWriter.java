package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 一种「按 Claim 身份隔离的物理输出类型」的写入扩展点。
 *
 * <p>用途：这是「新增一种 Worker 输出数据类型」的唯一实现入口。平台适配器
 * {@code DorisWorkerOutputWriterAdapter} 只按 {@code output_type} 从
 * {@link WorkerOutputTypeRegistry} 查表分派，不再包含 if/else 分支，
 * 因此新增输出类型不需要修改平台分派代码。</p>
 *
 * <p>实现职责（顺序不可颠倒）：</p>
 * <ol>
 *   <li>{@link #parse}：把 Executor 输出的正文解析成业务行；格式非法必须抛
 *       {@link IllegalArgumentException} 并携带稳定错误码，不能返回 {@code null} 冒充成功。</li>
 *   <li>{@link #read}：按完整 Claim 四元组读取已存在的物理行，用于重试幂等与内容冲突判定。</li>
 *   <li>{@link #insert}：写入物理行。返回行数不作为成功证据，调用方随后必须读回确认。</li>
 * </ol>
 *
 * <p>幂等语义（易误解行为）：适配器会先用 {@link #read} 判断是否已存在：
 * 已存在且内容相同则跳过 {@link #insert}。已存在但内容不同时，默认抛
 * {@code OutputConflictException}；若 {@link #resumeIncompleteClaimWrite()} 为
 * {@code true}，则进入 {@link #insert}，由实现核对已有行、补齐缺失行或失败关闭。
 * 实现不得用覆盖写掩盖内容冲突。</p>
 */
public interface ClaimOutputTypeWriter {

    /** 输出类型声明；同时提供 output_type 标识、物理表、Storage Profile 与 Schema Digest 口径。 */
    ClaimOutputSchema schema();

    /**
     * 声明本输出类型中允许为真正 NULL 的业务列。
     *
     * <p>默认返回空集，因此既有输出类型的行为完全不变：它们仍走严格入口，每个业务列必须
     * 存在、是文本且非空白。</p>
     *
     * <p>只有确实需要表达「来源未提供该字段」的输出类型才覆盖本方法，并且必须同时满足：</p>
     * <ol>
     *   <li>{@link ClaimOutputSchema.Column#nullable()} 为 {@code true}；</li>
     *   <li>Doris 物理列声明为 {@code NULL}；</li>
     *   <li>实现类使用可空规范化编码（{@code ClaimRowCanonicalizer.canonicalBytesNullable}）。</li>
     * </ol>
     * <p>三者不一致会导致 {@code DESC} 核验或摘要核验失败，属于必须修正的实现错误。</p>
     */
    default java.util.Set<String> nullableColumns() {
        return java.util.Set.of();
    }

    /**
     * 解析 Executor 输出正文。
     *
     * @param outputContent Executor 产出的完整 JSON 正文
     * @param claimIdentity 本次执行的 Claim 四元组，将写入物理行的 KEY 列
     * @return 业务行；字段顺序必须与 {@link ClaimOutputSchema#columnNames()} 一致
     * @throws IllegalArgumentException 正文格式非法；错误码会原样向上暴露，便于定位
     */
    CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity);

    /** 按完整 Claim 四元组读取；不存在返回 {@link ReadResult#notFound()}。 */
    ReadResult read(ClaimIdentity claimIdentity);

    /**
     * 本 Claim 对应的物理行数。默认 1，既有单行输出类型无需覆盖。
     *
     * <p>多行批次必须返回实际物理行数 N，且与 Manifest {@code rowCount} 一致。</p>
     */
    default long rowCount(CanonicalRow row) {
        return 1L;
    }

    /** 插入一行；调用方随后会用 {@link #read} 读回确认，因此这里不需要判断重复。 */
    void insert(CanonicalRow row);

    /**
     * 已存在物理内容与本次 Claim 输出不完全一致时，是否允许进入 {@link #insert} 做恢复。
     *
     * <p>默认 {@code false}：内容不同即冲突，保持单行输出类型的既有语义。
     * 多行 Claim 批次在部分写入后，读回结果可能是合法但不完整的子集；此时必须返回
     * {@code true}，由 {@link #insert} 核对已有行并只补缺失行。真正的内容冲突仍由
     * {@link #insert} 失败关闭，不得覆盖已有行。</p>
     */
    default boolean resumeIncompleteClaimWrite() {
        return false;
    }

    /**
     * 物理定位符：指向本类型物理表中「恰好这一行」的受控 URI。
     *
     * <p>定位符只携带行身份，不携带连接地址、凭据或任意表名。平台侧会按固定表白名单和
     * Claim 四元组归属校验它，因此实现不得拼接调用方可控的片段。</p>
     */
    String physicalLocator(ClaimIdentity claimIdentity);

    /**
     * 写 Manifest 并返回输出工件。
     *
     * <p>默认实现按本类型的 Schema Digest、表名、逻辑对象和 Storage Profile 生成 Manifest v2 成员，
     * 与既有 ODS 链路完全一致。特殊存储（例如不以单行对象暴露）可覆盖本方法。</p>
     */
    default WorkerOutputWriter.OutputArtifact writeManifest(
            LocalWorkerManifestWriter manifestWriter,
            ClaimIdentity claimIdentity,
            CanonicalRow row,
            String physicalLocator,
            String resultDigest
    ) throws IOException {
        Path attemptDirectory = manifestWriter.attemptDirectory(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        manifestWriter.ensureDirectory(attemptDirectory);
        byte[] canonicalBytes = row.canonicalBytes();
        LocalWorkerManifestWriter.WrittenManifest manifest = manifestWriter.writeClaimRowManifest(
                attemptDirectory,
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                physicalLocator,
                row.contentDigest(),
                canonicalBytes.length,
                "DORIS",
                schema().storageProfileId(),
                schema().table(),
                schema().logicalObjectId(),
                schema().schemaDigest(),
                rowCount(row));
        return new WorkerOutputWriter.OutputArtifact(
                manifest.manifestRef(), resultDigest, manifest.manifestDigest());
    }

    /**
     * 从 Executor 输出正文中读取 {@code output_type}；缺省或非文本返回 {@code null}，
     * 表示该正文属于无类型标识的旧版兼容输出。
     */
    static String outputTypeOf(ObjectMapper mapper, String outputContent) {
        Objects.requireNonNull(mapper, "mapper");
        final JsonNode root;
        try {
            root = mapper.readTree(outputContent);
        } catch (IOException exception) {
            return null;
        }
        if (root == null || !root.isObject() || !root.has("output_type")) {
            return null;
        }
        JsonNode value = root.get("output_type");
        return value.isTextual() ? value.textValue() : null;
    }

    /** 读取结果：{@code present=false} 时必须没有行。 */
    record ReadResult(boolean present, CanonicalRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("CLAIM_OUTPUT_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(CanonicalRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    /** 物理行身份：完整 Claim 四元组。业务主键不承担物理幂等职责。 */
    record ClaimIdentity(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        public ClaimIdentity {
            requireSegment(taskId, "taskId");
            requireSegment(attemptId, "attemptId");
            if (fencingToken < 1 || claimGeneration < 1) {
                throw new IllegalArgumentException("CLAIM_IDENTITY_INVALID");
            }
        }

        private static void requireSegment(String value, String name) {
            if (value == null || !value.matches("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")) {
                throw new IllegalArgumentException(name + " is not a safe Claim identity segment");
            }
        }
    }

    /** 适配器用于统一构造错误码的辅助方法，避免各实现重复拼装。 */
    static IllegalArgumentException invalid(String code) {
        return new IllegalArgumentException(code);
    }
}
