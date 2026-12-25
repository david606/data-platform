package com.mtx.dataplatform.workerruntime.execution.executor;


import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 可配置的本地 Executor，用于在不引入业务逻辑的前提下验证 SPI。
 * 它只返回结构化结果；既不能写输出，也不能提交 Worker 状态。
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.mock",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = false)
public class MockWorkerExecutor implements WorkerExecutor {

    static final String DEFAULT_OUTPUT_CONTENT = "{\"rows\":[{\"order_id\":\"ORDER-POC-001\"}]}";

    private final Mode mode;
    private final String outputContent;
    private final String failureCategory;
    private final String safeErrorCode;

    public MockWorkerExecutor(
            @Value("${worker-runtime.executor.mock.mode:SUCCEEDED}") String mode,
            @Value("${worker-runtime.executor.mock.output-content:" + DEFAULT_OUTPUT_CONTENT + "}") String outputContent,
            @Value("${worker-runtime.executor.mock.failure-category:MOCK_EXECUTOR_FAILURE}") String failureCategory,
            @Value("${worker-runtime.executor.mock.safe-error-code:MOCK_EXECUTOR_FAILED}") String safeErrorCode) {
        try {
            this.mode = Mode.valueOf(mode);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("INVALID_MOCK_EXECUTOR_MODE", exception);
        }
        // Compose 可能传入一个显式为空的环境变量值；这里把它当作未设置处理，
        // 这样 mock 仍然会输出符合读取契约的结构。
        this.outputContent = outputContent == null || outputContent.isBlank()
                ? DEFAULT_OUTPUT_CONTENT
                : outputContent;
        if (this.mode == Mode.SUCCEEDED) {
            // 成功输出必须符合 Worker Output v2 共享内容契约；非法配置在 Executor 边界失败，不进入 Writer。
            try {
                WorkerOutputContentContract.decode(this.outputContent);
            } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
                throw new IllegalArgumentException(
                        "INVALID_MOCK_EXECUTOR_OUTPUT_CONTENT: " + exception.code(), exception);
            }
        }
        this.failureCategory = failureCategory;
        this.safeErrorCode = safeErrorCode;
    }

    @Override
    public String taskType() {
        return "PIPELINE_EXECUTION";
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (context == null || context.snapshot() == null) {
            throw new IllegalArgumentException("EXECUTION_SNAPSHOT_REQUIRED");
        }
        if (!taskType().equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("MOCK_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        return mode == Mode.SUCCEEDED
                ? WorkerExecutionResult.succeeded(outputContent)
                : WorkerExecutionResult.failed(failureCategory, safeErrorCode);
    }

    private enum Mode {
        SUCCEEDED,
        FAILED
    }
}
