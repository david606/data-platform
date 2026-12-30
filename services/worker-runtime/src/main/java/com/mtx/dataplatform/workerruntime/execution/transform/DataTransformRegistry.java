package com.mtx.dataplatform.workerruntime.execution.transform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 按 {@code transformId} 索引 {@link DataTransformHandler}。
 *
 * <p>与 {@code WorkerExecutorRegistry}、{@code WorkerOutputTypeRegistry} 同一纪律：
 * 标识非法或重复时启动失败，不以注入顺序任选一个实现。未注册的 id 返回 {@code null}，
 * 由 Executor 转成 {@code DATA_TRANSFORM_UNKNOWN}。</p>
 */
public final class DataTransformRegistry {

    private static final Logger log = LoggerFactory.getLogger(DataTransformRegistry.class);

    private static final String TRANSFORM_ID_PATTERN = "[a-z0-9-]{1,64}";

    private final Map<String, DataTransformHandler> handlersByTransformId;

    public DataTransformRegistry(List<DataTransformHandler> handlers) {
        Objects.requireNonNull(handlers, "handlers");
        Map<String, DataTransformHandler> indexed = new LinkedHashMap<>();
        for (DataTransformHandler handler : handlers) {
            Objects.requireNonNull(handler, "data transform handler");
            String transformId = handler.transformId();
            if (transformId == null || !transformId.matches(TRANSFORM_ID_PATTERN)) {
                throw new IllegalStateException("INVALID_DATA_TRANSFORM_ID:"
                        + handler.getClass().getName() + " transformId=" + transformId);
            }
            DataTransformHandler previous = indexed.putIfAbsent(transformId, handler);
            if (previous != null) {
                throw new IllegalStateException("DUPLICATE_DATA_TRANSFORM_ID:" + transformId
                        + " [declared by " + previous.getClass().getName()
                        + " and " + handler.getClass().getName() + "]"
                        + "; each transformId must have exactly one handler");
            }
        }
        this.handlersByTransformId = Map.copyOf(indexed);
        if (!this.handlersByTransformId.isEmpty()) {
            log.info("Registered DATA_TRANSFORM handlers: transformIds={}",
                    this.handlersByTransformId.keySet());
        }
    }

    /** 未注册返回 {@code null}，由调用方失败关闭。 */
    public DataTransformHandler resolve(String transformId) {
        return transformId == null ? null : handlersByTransformId.get(transformId);
    }

    /** 已注册的 transformId，按注册顺序。 */
    public List<String> transformIds() {
        return List.copyOf(handlersByTransformId.keySet());
    }
}
