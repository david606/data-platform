package com.mtx.dataplatform.ingestion.event;

import java.time.Instant;

/** 原始记录与其发布意图一起提交成功后返回的稳定确认回执。 */
public record IngestionReceipt(
        String ingestionId,
        String eventId,
        String sourceId,
        String sourceInstanceId,
        String sourceEventId,
        String businessEventType,
        Instant receivedAt,
        boolean duplicate) {
}
