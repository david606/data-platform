package com.mtx.dataplatform.contracts;

import java.time.Instant;

/**
 * <pre>
 * 平台事件统一封套
 * 用途：定义跨平台服务交换事件时共享的元数据结构，Payload 按独立 Schema 版本演进。
 * 1. eventId 是事件幂等标识，eventType 标识业务事件语义，schemaVersion 标识 Payload 结构版本。
 * 2. createdAt 是生产者 Outbox 持久化时间，不是 Kafka Broker 追加或发送确认时间。
 * 3. producer 标识平台服务；外部业务来源应放在 Payload 中。
 * 4. correlationId 与 causationId 用于请求链路和事件因果关系追踪。
 * </pre>
 */
public record PlatformEventEnvelope<T>(
        String eventId,
        String eventType,
        int schemaVersion,
        Instant occurredAt,
        Instant createdAt,
        String producer,
        String subject,
        String correlationId,
        String causationId,
        T payload) {
}
