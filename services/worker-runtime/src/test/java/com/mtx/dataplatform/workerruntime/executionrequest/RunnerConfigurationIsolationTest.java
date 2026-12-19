package com.mtx.dataplatform.workerruntime.executionrequest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Runner 配置隔离的回归测试。
 *
 * 背景：Spring 的属性源优先级中 systemEnvironment 高于 @SpringBootTest(properties=...)。
 * 开发者若为本地 POC 执行 export 过 WORKER_RUNTIME_RUNNER_TARGET_TASK_ID 等变量，
 * Kafka 端到端测试的 runner.enabled=true 会被环境变量覆盖，Runner 被固定到某个
 * 已完成的 Task 而领取不到测试自己创建的任务，最终超时失败。
 *
 * 本测试证明：即使外部 Shell 设置了这些环境变量，测试上下文里的 Runner 配置
 * 仍然由测试自身（@DynamicPropertySource）决定，而不是被环境变量左右。
 *
 * 这是一个纯配置断言测试，不启动 Kafka、不访问数据库、不领取任何任务。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class RunnerConfigurationIsolationTest {

    @Autowired
    private Environment environment;

    /**
     * 与真实 Kafka 端到端测试一致地钉住 Runner 配置。
     * 若没有这段，外部环境变量会生效，本测试将失败——这正是我们要防止的回归。
     */
    @DynamicPropertySource
    static void pinRunnerConfiguration(DynamicPropertyRegistry registry) {
        registry.add("worker-runtime.executor.mock.enabled", () -> "false");
        registry.add("worker-runtime.runner.enabled", () -> "true");
        // WorkerExecutionPollingLoop 构造期要求所有时长参数为正数且 heartbeat < lease，
        // 因此这里必须提供完整的一组值，否则上下文启动即失败。
        registry.add("worker-runtime.runner.poll-delay", () -> "50ms");
        registry.add("worker-runtime.runner.max-concurrency", () -> "1");
        registry.add("worker-runtime.runner.lease-duration", () -> "10s");
        registry.add("worker-runtime.runner.heartbeat-interval", () -> "2s");
        registry.add("worker-runtime.runner.shutdown-timeout", () -> "10s");
        registry.add("worker-runtime.runner.target-task-id", () -> "");
        registry.add("worker-runtime.runner.target-attempt-id", () -> "");
        registry.add("worker-runtime.runner.max-claims", () -> "");
    }

    @Test
    void runnerConfigurationComesFromTheTestNotTheShell() {
        // 外部 Shell 若设置 WORKER_RUNTIME_RUNNER_ENABLED=false，此处仍必须是 true。
        assertThat(environment.getProperty("worker-runtime.runner.enabled"))
                .as("测试必须自己决定 Runner 是否启用，不能被 Shell 的 WORKER_RUNTIME_RUNNER_ENABLED 覆盖")
                .isEqualTo("true");

        // 外部 Shell 若设置目标 Task/Attempt，此处必须为空，否则会领取不到测试自己的任务。
        assertThat(environment.getProperty("worker-runtime.runner.target-task-id"))
                .as("Runner 目标过滤不得继承 Shell 的 WORKER_RUNTIME_RUNNER_TARGET_TASK_ID")
                .isEmpty();
        assertThat(environment.getProperty("worker-runtime.runner.target-attempt-id"))
                .as("Runner 目标过滤不得继承 Shell 的 WORKER_RUNTIME_RUNNER_TARGET_ATTEMPT_ID")
                .isEmpty();
        assertThat(environment.getProperty("worker-runtime.runner.max-claims"))
                .as("Runner 领取上限不得继承 Shell 的 WORKER_RUNTIME_RUNNER_MAX_CLAIMS")
                .isEmpty();

        // Mock Executor 必须关闭，避免测试误用模拟输出当作真实执行证据。
        assertThat(environment.getProperty("worker-runtime.executor.mock.enabled"))
                .as("测试不得继承 Shell 的 WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED")
                .isEqualTo("false");
    }

    @Test
    void documentsThatTheShellValueIsIgnoredRatherThanAbsent() {
        // 明确记录设计意图：这里不是"环境变量不存在"，而是"测试值优先于环境变量"。
        // 若将来有人删掉 @DynamicPropertySource，本测试会在开发者设置了环境变量的机器上失败，
        // 从而在本地就被发现，而不是等到 CI 或某个同事的机器上才暴露。
        String shellValue = System.getenv("WORKER_RUNTIME_RUNNER_ENABLED");
        String effectiveValue = environment.getProperty("worker-runtime.runner.enabled");
        assertThat(effectiveValue)
                .as("Shell 值=%s，有效值必须是测试声明的 true", shellValue)
                .isEqualTo("true");
    }
}
