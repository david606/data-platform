package com.mtx.dataplatform.workerruntime.doris;

/**
 * 真实 Doris 集成测试的目标配置不可用。
 *
 * <p>继承 {@link IllegalStateException}，保持与既有「配置不满足即中止且不连接」的行为一致。
 * 抛出该异常的路径必须发生在任何 JDBC 连接建立之前。</p>
 */
public class DorisIntegrationTestConfigurationException extends IllegalStateException {

    public DorisIntegrationTestConfigurationException(String message) {
        super(message);
    }

    public DorisIntegrationTestConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
