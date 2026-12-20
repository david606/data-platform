package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 按 {@code output_type} 解析物理输出写入实现。
 *
 * <p>用途：替代适配器中原先按输出类型硬编码的 if/else。新增输出类型只需实现
 * {@link ClaimOutputTypeWriter} 并注册为 Spring Bean，不需要修改本类或适配器。</p>
 *
 * <p>失败关闭语义：以下情况直接抛 {@link IllegalStateException} 使应用启动失败，
 * 而不是任选一个实现：</p>
 * <ol>
 *   <li>输出类型标识不合法（必须匹配 {@code [A-Z][A-Z0-9_]{0,63}}）；</li>
 *   <li>两个实现声明了相同 output_type；</li>
 *   <li>两个实现声明了相同 Storage Profile（会导致 Manifest 路由歧义）；</li>
 *   <li>同一实现内表名、逻辑对象或 Storage Profile 为空。</li>
 * </ol>
 *
 * <p>运行期未知 output_type 抛 {@link UnsupportedOutputTypeException}，由调用方转换为
 * 可诊断的失败，不会静默退化为其他类型的写入路径。</p>
 *
 * <p>装配方式：本类不带 {@code @Component}，由 {@code DorisWorkerOutputConfiguration} 显式声明为 Bean。
 * 这样「只有启用 Doris 才存在 Writer」的装配边界保持一致，只导入该配置的上下文测试也能得到
 * 与生产相同的分派行为。</p>
 */
public class WorkerOutputTypeRegistry {

    private final Map<String, ClaimOutputTypeWriter> writersByOutputType;

    public WorkerOutputTypeRegistry(List<ClaimOutputTypeWriter> writers) {
        Objects.requireNonNull(writers, "writers");
        Map<String, ClaimOutputTypeWriter> indexed = new LinkedHashMap<>();
        Map<String, String> profileOwners = new LinkedHashMap<>();
        for (ClaimOutputTypeWriter writer : writers) {
            Objects.requireNonNull(writer, "claim output writer");
            ClaimOutputSchema schema = Objects.requireNonNull(writer.schema(), "writer schema");
            String outputType = schema.outputType();
            if (!outputType.matches("[A-Z][A-Z0-9_]{0,63}")) {
                throw new IllegalStateException("INVALID_WORKER_OUTPUT_TYPE:" + outputType);
            }
            if (indexed.putIfAbsent(outputType, writer) != null) {
                throw new IllegalStateException("DUPLICATE_WORKER_OUTPUT_TYPE:" + outputType);
            }
            // 一个 Storage Profile 只能由一个输出类型拥有：Manifest 只携带 Profile 标识，
            // 若两个类型共用 Profile，Reader 无法区分物理表，故在启动期拒绝。
            String previousOwner = profileOwners.putIfAbsent(schema.storageProfileId(), outputType);
            if (previousOwner != null) {
                throw new IllegalStateException("DUPLICATE_WORKER_OUTPUT_STORAGE_PROFILE:"
                        + schema.storageProfileId() + " claimed by " + previousOwner + " and " + outputType);
            }
        }
        this.writersByOutputType = Map.copyOf(indexed);
    }

    /** 按输出类型解析；未知类型抛 {@link UnsupportedOutputTypeException}。 */
    public ClaimOutputTypeWriter resolve(String outputType) {
        if (outputType == null || outputType.isBlank()) {
            throw new IllegalArgumentException("WORKER_OUTPUT_TYPE_REQUIRED");
        }
        ClaimOutputTypeWriter writer = writersByOutputType.get(outputType);
        if (writer == null) {
            throw new UnsupportedOutputTypeException(outputType);
        }
        return writer;
    }

    /** 是否已注册该输出类型；用于区分「无类型标识的旧版输出」与「声明了未注册类型」。 */
    public boolean supports(String outputType) {
        return outputType != null && writersByOutputType.containsKey(outputType);
    }

    /** 已注册的输出类型标识，按注册顺序；便于启动日志与诊断。 */
    public List<String> outputTypes() {
        return List.copyOf(writersByOutputType.keySet());
    }

    public static class UnsupportedOutputTypeException extends IllegalArgumentException {
        public UnsupportedOutputTypeException(String outputType) {
            super("UNSUPPORTED_WORKER_OUTPUT_TYPE:" + outputType);
        }
    }
}
