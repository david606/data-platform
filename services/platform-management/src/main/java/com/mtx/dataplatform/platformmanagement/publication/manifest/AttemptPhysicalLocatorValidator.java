package com.mtx.dataplatform.platformmanagement.publication.manifest;

/**
 * <pre>
 * Attempt 物理定位隔离校验策略
 * 用途：由具体存储适配策略判断物理定位符是否受控且属于指定 Attempt 的隔离命名空间。
 * 1. 实现必须同时校验定位符协议/格式和 taskId、attemptId、fencingToken、claimGeneration 归属。
 * 2. claimGeneration 为 null 仅表示兼容旧版无代次 Manifest；此时只允许无代次物理定位符。
 * 2. 不支持的协议、任意外部 URL、跨 Attempt 或无法确定归属的定位符必须返回 false。
 * 3. 不提供默认放行实现；未配置真实策略时，Manifest 解析不得继续。
 * 4. 该接口不访问数据库，也不执行物理对象读取。
 * </pre>
 */
@FunctionalInterface
public interface AttemptPhysicalLocatorValidator {

    /**
     * <pre>
     * 校验物理定位符的受控格式及 Attempt 归属
     * 用途：拒绝非受控定位符，并确保对象只属于当前固定执行身份的隔离空间。
     * </pre>
     */
    boolean isAllowedForAttempt(
            String physicalLocator,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    );
}
