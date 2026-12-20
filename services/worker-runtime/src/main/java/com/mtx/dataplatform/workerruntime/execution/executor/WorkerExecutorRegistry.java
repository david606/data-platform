package com.mtx.dataplatform.workerruntime.execution.executor;

import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按 Registration 快照中的不可变 taskType 解析唯一 Executor。
 *
 * <p>第一版刻意使用 Spring 的普通 Bean 组合，而不是动态类加载：新增实现是一次注册操作；
 * 重复的 taskType 归属会让应用启动失败，而不是任选一个 Bean。</p>
 *
 * <p>易踩陷阱（本类已专门改善诊断）：平台内置的 {@code MockWorkerExecutor} 与
 * {@code OrderWorkerExecutor} 都声明 {@code PIPELINE_EXECUTION}，二者靠
 * {@code worker-runtime.executor.mock.enabled} 互斥。如果新 Executor 也使用
 * {@code PIPELINE_EXECUTION}，在 mock 开启时会有两个 Bean 声明同一 taskType。
 * 因此冲突信息会同时列出「冲突的 Bean 名」和「涉及的配置开关」，避免只看到
 * {@code DUPLICATE_WORKER_EXECUTOR_TASK_TYPE} 却不知道是哪个配置造成的。</p>
 */
@Component
public class WorkerExecutorRegistry {

    private static final Logger log = LoggerFactory.getLogger(WorkerExecutorRegistry.class);

    /** 平台内置、需要显式提示互斥开关的 taskType。 */
    private static final String PIPELINE_EXECUTION = "PIPELINE_EXECUTION";
    private static final String MOCK_SWITCH = "worker-runtime.executor.mock.enabled";

    private final Map<String, WorkerExecutor> executorsByTaskType;
    private final Map<String, String> beanNamesByTaskType;

    /** Spring 注入路径：保留 Bean 名，用于生成可定位的冲突诊断。 */
    @Autowired
    public WorkerExecutorRegistry(Map<String, WorkerExecutor> executors) {
        this(executors, true);
    }

    /** 测试与手工装配路径：没有 Bean 名，诊断退化为类名。 */
    public WorkerExecutorRegistry(List<WorkerExecutor> executors) {
        this(indexAnonymous(executors), false);
    }

    private WorkerExecutorRegistry(Map<String, WorkerExecutor> executors, boolean named) {
        Map<String, WorkerExecutor> indexed = new LinkedHashMap<>();
        Map<String, String> owners = new LinkedHashMap<>();
        for (Map.Entry<String, WorkerExecutor> entry : executors.entrySet()) {
            WorkerExecutor executor = entry.getValue();
            String owner = named ? entry.getKey() : describe(executor);
            if (executor == null || executor.taskType() == null
                    || !executor.taskType().matches("[A-Z][A-Z0-9_]{0,63}")) {
                throw new IllegalStateException("INVALID_WORKER_EXECUTOR_TASK_TYPE:" + owner);
            }
            String taskType = executor.taskType();
            WorkerExecutor previous = indexed.putIfAbsent(taskType, executor);
            if (previous != null) {
                throw new IllegalStateException(duplicateMessage(
                        taskType, owners.get(taskType), owner));
            }
            owners.put(taskType, owner);
        }
        this.executorsByTaskType = Map.copyOf(indexed);
        this.beanNamesByTaskType = Map.copyOf(owners);
        if (!this.executorsByTaskType.isEmpty()) {
            log.info("Registered Worker Executors: taskTypes={} owners={}",
                    this.executorsByTaskType.keySet(), this.beanNamesByTaskType);
        }
    }

    public WorkerExecutor resolve(ExecutionSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("EXECUTION_SNAPSHOT_REQUIRED");
        }
        return resolve(snapshot.taskType());
    }

    public WorkerExecutor resolve(String taskType) {
        if (taskType == null || taskType.isBlank()) {
            throw new IllegalArgumentException("EXECUTOR_TASK_TYPE_REQUIRED");
        }
        WorkerExecutor executor = executorsByTaskType.get(taskType);
        if (executor == null) {
            throw new UnsupportedTaskTypeException(taskType);
        }
        return executor;
    }

    /** 已注册的 taskType，按注册顺序；用于启动日志、诊断接口与文档示例核对。 */
    public List<String> taskTypes() {
        return List.copyOf(executorsByTaskType.keySet());
    }

    /** 声明某个 taskType 的 Bean 名（或类名）；未注册返回 {@code null}。 */
    public String ownerOf(String taskType) {
        return taskType == null ? null : beanNamesByTaskType.get(taskType);
    }

    private static Map<String, WorkerExecutor> indexAnonymous(List<WorkerExecutor> executors) {
        if (executors == null) {
            throw new IllegalArgumentException("executors must not be null");
        }
        Map<String, WorkerExecutor> byName = new LinkedHashMap<>();
        int index = 0;
        for (WorkerExecutor executor : executors) {
            byName.put("#" + index++ + ":" + describe(executor), executor);
        }
        return byName;
    }

    private static String describe(WorkerExecutor executor) {
        return executor == null ? "null" : executor.getClass().getSimpleName();
    }

    private static String duplicateMessage(String taskType, String firstOwner, String secondOwner) {
        // 保留既有前缀与格式，使已有诊断脚本和测试继续有效；补充归属与修复指引便于定位。
        String base = "DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:" + taskType
                + " [declared by " + firstOwner + " and " + secondOwner + "]";
        if (PIPELINE_EXECUTION.equals(taskType)) {
            // 内置两个 Executor 共用该 taskType，互斥依赖单一布尔开关；把修复指引直接放进异常。
            return base + "; platform built-in executors share this taskType and are mutually exclusive via "
                    + MOCK_SWITCH + " — set it explicitly to true or false, or use a distinct taskType "
                    + "for the new executor";
        }
        return base + "; each taskType must have exactly one owning executor";
    }

    public static class UnsupportedTaskTypeException extends RuntimeException {
        public UnsupportedTaskTypeException(String taskType) {
            super("WORKER_EXECUTOR_NOT_FOUND:" + taskType);
        }
    }
}
