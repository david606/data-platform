package com.mtx.dataplatform.platformmanagement.publication.pointer;

import java.time.LocalDateTime;

/**
 * <pre>
 * Dataset Published Pointer 快照
 * 用途：表示某个 Dataset 当前已发布版本、Publication 和单调递增 Revision。
 * 1. Data Service 必须通过 Pointer 解析当前 Dataset Version，不得推断最新分区或任务。
 * 2. pointerRevision 用于条件更新和并发冲突检测。
 * </pre>
 */
public record PublishedPointer(
        String datasetId,
        String currentDatasetVersionId,
        String currentPublicationId,
        long pointerRevision,
        LocalDateTime updatedAt
) {
}
