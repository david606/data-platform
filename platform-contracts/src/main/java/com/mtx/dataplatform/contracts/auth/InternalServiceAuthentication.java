package com.mtx.dataplatform.contracts.auth;

/**
 * <pre>
 * 内部服务间认证的共享契约。
 * 用途：统一 Worker 与 Ingestion 之间「服务身份令牌」的头名称与服务标识，避免两端各写一套字面量。
 *
 * 1. 只定义稳定的传输契约，不包含任何凭证内容或校验逻辑。
 * 2. 与 {@link CallerAuthentication} 严格分离：后者服务 Gateway → Identity 与终端调用方，
 *    本契约服务 Worker → Ingestion 的服务身份。两套令牌不得互相替代或复用。
 * 3. {@code X-Service-Token} 只用于内部服务间调用，不得转发给终端调用方，也不得写入日志。
 * </pre>
 */
public final class InternalServiceAuthentication {

    /** 内部服务提交服务身份令牌使用的请求头。 */
    public static final String SERVICE_TOKEN_HEADER = "X-Service-Token";

    /** Worker Runtime 的服务标识。原始报文读取接口只授权该身份。 */
    public static final String WORKER_RUNTIME_SERVICE_ID = "worker-runtime";

    private InternalServiceAuthentication() {
    }
}
