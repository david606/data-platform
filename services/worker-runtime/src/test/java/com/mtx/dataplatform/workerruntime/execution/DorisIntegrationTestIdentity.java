package com.mtx.dataplatform.workerruntime.execution;

import java.util.UUID;

/**
 * 为真实 Doris 集成测试生成本次 JVM 运行专属的物理身份后缀。
 *
 * <p>测试数据和 Manifest 保留在 POC 环境中，不做清理；因此每次运行必须使用新身份，
 * 同时保留各测试原有的“身份已存在则停止”保护，避免覆盖历史证据。</p>
 */
final class DorisIntegrationTestIdentity {

    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "");

    private DorisIntegrationTestIdentity() {
    }

    static String task(String prefix) {
        return prefix + "-" + RUN_SUFFIX;
    }

    static String attempt(String prefix) {
        return prefix + "-" + RUN_SUFFIX;
    }
}
