package com.mtx.dataplatform.dataservice.queryexecution;

/**
 * 标识一次查询执行收到取消请求的原因，不代表底层操作已经停止。
 */
public enum QueryCancellationReason {
    /** 执行预算耗尽，由查询执行协调层记录。 */
    EXECUTION_TIMEOUT,
    /** 由经过验证的 HTTP/Servlet 生命周期适配层报告客户端断开。 */
    CLIENT_DISCONNECTED,
    /** 由未来的平台内部调用方主动取消。 */
    CALLER_CANCELLED
}
