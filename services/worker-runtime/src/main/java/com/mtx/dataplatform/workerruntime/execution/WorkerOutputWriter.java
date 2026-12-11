package com.mtx.dataplatform.workerruntime.execution;

/**
 * Worker 输出持久化端口。
 *
 * Runner 的结果提交事务只依赖该端口，不依赖本地文件系统实现。
 * 实现必须按 Task、Attempt、Fencing Token 和 Claim Generation 隔离输出，
 * 对同一 Claim 的相同内容提供幂等语义；该端口不拥有 Task 状态或 Dataset 发布权。
 *
 * 首期 LocalFile 实现用于本地模拟和 CI。未来 Doris Adapter 必须在此边界之外
 * 实现目标物理写入及可验证完成证明，不能把本地文件摘要冒充 Doris 对象版本。
 */
public interface WorkerOutputWriter {

    /**
     * 在提交结果前持久化成功输出。调用方必须先在结果事务内验证当前 Claim。
     */
    OutputArtifact persistForClaim(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String outputContent
    );

    /** 输出引用与摘要事实；不代表 Task Control 已接受结果或 Dataset 已发布。 */
    record OutputArtifact(String outputManifestRef, String resultDigest, String manifestDigest) {
    }
}
