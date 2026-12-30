package com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.duplicate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformHandler;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 扫描路径上与 {@link DuplicateScanTransformHandlerA} 共用同一 transformId，仅用于装配失败测试。
 */
@Component
public final class DuplicateScanTransformHandlerB implements DataTransformHandler {

    public DuplicateScanTransformHandlerB(ObjectMapper mapper, PublishedFuiouOrderLookup lookup) {
        Objects.requireNonNull(mapper, "mapper");
        Objects.requireNonNull(lookup, "lookup");
    }

    @Override
    public String transformId() {
        return "duplicate-scan-transform";
    }

    @Override
    public WorkerExecutionResult transform(String orderId) {
        throw new UnsupportedOperationException("not used");
    }
}
