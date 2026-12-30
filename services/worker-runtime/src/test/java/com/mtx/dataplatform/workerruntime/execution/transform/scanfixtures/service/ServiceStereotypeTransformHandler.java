package com.mtx.dataplatform.workerruntime.execution.transform.scanfixtures.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformHandler;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * 使用 {@code @Service} 声明的 Handler，验证过滤器按合并注解识别组件。
 */
@Service
public final class ServiceStereotypeTransformHandler implements DataTransformHandler {

    public ServiceStereotypeTransformHandler(ObjectMapper mapper, PublishedFuiouOrderLookup lookup) {
        Objects.requireNonNull(mapper, "mapper");
        Objects.requireNonNull(lookup, "lookup");
    }

    @Override
    public String transformId() {
        return "service-stereotype-transform";
    }

    @Override
    public WorkerExecutionResult transform(String orderId) {
        throw new UnsupportedOperationException("not used");
    }
}
