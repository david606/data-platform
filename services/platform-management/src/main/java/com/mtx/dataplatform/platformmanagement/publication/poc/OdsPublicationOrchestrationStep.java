package com.mtx.dataplatform.platformmanagement.publication.poc;

/**
 * ODS 发布编排步骤顺序。Worker 执行与 Task 创建由调用方在编排外完成。
 */
public enum OdsPublicationOrchestrationStep {
    SNAPSHOT_WORKER_POINTER,
    FETCH_ACCEPTED_EXECUTION_RESULT,
    CREATE_WRITE_INTENT,
    REGISTER_MANIFEST,
    RUN_VALIDATION,
    PREPARE_PUBLICATION,
    PUBLISH_DATASET,
    VERIFY_ODS_PUBLISHED_POINTER,
    VERIFY_WORKER_POINTER_UNCHANGED
}