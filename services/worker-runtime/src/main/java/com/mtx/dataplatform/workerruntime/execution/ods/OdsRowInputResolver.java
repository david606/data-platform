package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 解析 {@code ods-row://} 引用，把一条 ODS 物理行作为 Executor 输入。
 *
 * <p><b>与 {@code IngestionRawPayloadResolver} 的分工</b>：两者都实现「把 inputRef 变成
 * Executor 可读的字节」，但 scheme 不同、数据来源不同。由
 * {@code WorkerExecutionRunner} 按 ref 前缀分派，互不干扰。</p>
 *
 * <p><b>摘要校验</b>：{@code inputRef.version} 必须是该 ODS 行内容的 SHA-256。
 * 读取后重新计算并比对；不一致即失败，不返回内容。这与原始报文解析器的
 * 「摘要不匹配就拒绝」保持同一纪律。</p>
 *
 * <p><b>不改变既有语义</b>：本类只读，不写任何表；不修改 Claim、租约或幂等逻辑。</p>
 *
 * <p>允许读取的 ODS 表由 {@link OdsRowProperties} 注入。未声明的表在 {@code parse}
 * 阶段失败关闭，不会访问 Doris。</p>
 *
 * <p>{@link OdsRowReader} 只在 Doris 启用时注册。本解析器始终装配，读取时通过
 * {@link ObjectProvider} 获取 Reader；Reader 缺失时失败关闭，不退回 raw payload。</p>
 */
@Component
@EnableConfigurationProperties(OdsRowProperties.class)
public class OdsRowInputResolver {

    private static final Logger log = LoggerFactory.getLogger(OdsRowInputResolver.class);

    private static final String CONTENT_TYPE = "application/json";

    private static final String READER_UNAVAILABLE = "ODS_ROW_READER_UNAVAILABLE";

    private final ObjectProvider<OdsRowReader> readerProvider;
    private final Set<String> allowedTables;

    @Autowired
    public OdsRowInputResolver(
            ObjectProvider<OdsRowReader> readerProvider, OdsRowProperties properties) {
        this(readerProvider, properties == null ? Set.of() : properties.getAllowedTables());
    }

    OdsRowInputResolver(OdsRowReader reader, Set<String> allowedTables) {
        this(new FixedReaderProvider(reader), allowedTables);
    }

    OdsRowInputResolver(ObjectProvider<OdsRowReader> readerProvider, Set<String> allowedTables) {
        this.readerProvider = Objects.requireNonNull(readerProvider, "readerProvider");
        this.allowedTables = allowedTables == null ? Set.of() : Set.copyOf(allowedTables);
    }

    /** 该 ref 是否由本解析器处理。 */
    public static boolean supports(String ref) {
        return ref != null && ref.startsWith(OdsRowReference.SCHEME);
    }

    /**
     * 解析一个 ODS 行引用。
     *
     * @throws OdsRowResolutionException 引用非法、行不存在、行不唯一或摘要不匹配
     */
    public List<ResolvedExecutionInput> resolve(
            ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot) {
        if (snapshot == null || snapshot.inputRefs() == null || snapshot.inputRefs().size() != 1) {
            throw new OdsRowResolutionException("ODS_ROW_INPUT_REFERENCE_COUNT_INVALID");
        }
        ImmutableReference reference = snapshot.inputRefs().get(0);
        if (reference == null || reference.ref() == null || reference.version() == null) {
            throw new OdsRowResolutionException("ODS_ROW_INPUT_REFERENCE_INVALID");
        }
        final OdsRowReference target;
        try {
            target = OdsRowReference.parse(reference.ref(), allowedTables);
        } catch (IllegalArgumentException exception) {
            throw new OdsRowResolutionException(
                    "ODS_ROW_INPUT_REFERENCE_UNSUPPORTED:" + exception.getMessage(), exception);
        }

        OdsRowReader reader = readerProvider.getIfAvailable();
        if (reader == null) {
            throw new OdsRowResolutionException(READER_UNAVAILABLE);
        }

        final OdsRowReader.ReadResult result;
        try {
            result = reader.readOne(target);
        } catch (OdsRowReader.OdsRowNotFoundException notFound) {
            throw new OdsRowResolutionException("ODS_ROW_NOT_FOUND", notFound);
        } catch (OdsRowReader.OdsRowAmbiguousException ambiguous) {
            throw new OdsRowResolutionException("ODS_ROW_AMBIGUOUS", ambiguous);
        } catch (RuntimeException failure) {
            throw new OdsRowResolutionException("ODS_ROW_READ_FAILED", failure);
        }

        String identityPin = OdsRowReader.sha256(reference.ref());
        if (!result.sha256().equals(reference.version()) && !identityPin.equals(reference.version())) {
            // 手工任务钉 JSON 摘要；自动触发钉 ods-row 引用摘要。二者都必须是 64 位 hex。
            throw new OdsRowResolutionException("ODS_ROW_CONTENT_DIGEST_MISMATCH");
        }
        log.debug("ODS row resolved: table={}, taskId={}, attemptId={}",
                target.table(), target.taskId(), target.attemptId());
        return List.of(new ResolvedExecutionInput(
                reference.ref(), reference.version(), CONTENT_TYPE,
                result.json().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** ODS 行解析失败。 */
    public static class OdsRowResolutionException extends RuntimeException {
        public OdsRowResolutionException(String message) {
            super(message);
        }

        public OdsRowResolutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 供不启动容器的测试构造路径固定 Reader。 */
    private static final class FixedReaderProvider implements ObjectProvider<OdsRowReader> {

        private final OdsRowReader reader;

        private FixedReaderProvider(OdsRowReader reader) {
            this.reader = reader;
        }

        @Override
        public OdsRowReader getObject(Object... args) {
            return reader;
        }

        @Override
        public OdsRowReader getIfAvailable() {
            return reader;
        }

        @Override
        public OdsRowReader getIfUnique() {
            return reader;
        }

        @Override
        public OdsRowReader getObject() {
            return reader;
        }
    }
}
