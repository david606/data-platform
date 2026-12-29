package com.mtx.dataplatform.workerruntime;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 关闭当前测试 ApplicationContext 中的 Worker Runner 轮询。
 *
 * <p>Spring 属性源优先级中 systemEnvironment 高于 {@code @SpringBootTest(properties)}。
 * 开发者 Shell 或 {@code .env.dev} 若注入 {@code WORKER_RUNTIME_RUNNER_ENABLED=true}，
 * 未钉住该属性的 IT 会在 Claim 测试期间抢领 Work Item。
 * {@code @DynamicPropertySource} 优先于环境变量，因此这里显式关闭。
 *
 * <p>真正需要 Runner 的测试（E2E、ProcessRestart 子进程、RunnerConfigurationIsolation）
 * 不得实现本接口。
 */
public interface DisableWorkerRunner {

    @DynamicPropertySource
    static void disableWorkerRunner(DynamicPropertyRegistry registry) {
        registry.add("worker-runtime.runner.enabled", () -> "false");
    }
}
