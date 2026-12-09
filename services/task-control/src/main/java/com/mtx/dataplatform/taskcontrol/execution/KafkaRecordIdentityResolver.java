package com.mtx.dataplatform.taskcontrol.execution;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * <pre>
 * Kafka 物理记录身份解析器
 * 用途：为 Kafka 消费记录生成稳定的物理身份，供重试账本和死信转发使用。
 * 1. 身份由 Kafka Cluster ID 与 Topic ID 组成，避免仅使用可重建的 Topic 名称。
 * 2. 元数据查询设置超时；不可取得物理身份时失败关闭，不退化为名称身份。
 * 3. 本组件只解析元数据，不负责消费、重试或业务状态变更。
 * </pre>
 */
@Component
public class KafkaRecordIdentityResolver {

    private final AdminClient adminClient;
    private final Duration timeout;

    /**
     * <pre>
     * 构造 Kafka 物理身份解析器
     * 用途：注入 Kafka AdminClient 和元数据查询超时，确保身份解析具有明确的等待上限。
     * </pre>
     */
    public KafkaRecordIdentityResolver(AdminClient adminClient,
            @Value("${task-control.kafka.metadata-timeout:5s}") Duration timeout) {
        this.adminClient = adminClient;
        this.timeout = timeout;
    }

    /**
     * <pre>
     * 解析 Topic 对应的 Kafka 物理身份。
     * 用途：查询 Kafka Cluster ID 和 Topic ID，生成稳定的物理 Topic 身份；元数据不可用时失败关闭。
     * 1. 同时读取 Cluster ID 和 Topic ID，任一缺失均视为身份不可用。
     * 2. 元数据请求超时或失败向上抛出，调用方不得使用不稳定身份继续处理。
     * </pre>
     */
    public KafkaPhysicalIdentity resolve(String topic) {
        try {
            String clusterId = adminClient.describeCluster().clusterId()
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            String topicId = adminClient.describeTopics(Set.of(topic)).topicNameValues().get(topic)
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS).topicId().toString();
            if (clusterId == null || clusterId.isBlank() || topicId.isBlank()) {
                throw new IllegalStateException("KAFKA_PHYSICAL_IDENTITY_UNAVAILABLE");
            }
            return new KafkaPhysicalIdentity(clusterId, topicId);
        } catch (Exception exception) {
            throw new IllegalStateException("KAFKA_PHYSICAL_IDENTITY_UNAVAILABLE", exception);
        }
    }

    /**
     * <pre>
     * Kafka 物理记录身份
     * 用途：标识特定 Kafka 集群中的特定 Topic 实例。
     * </pre>
     */
    public record KafkaPhysicalIdentity(String clusterId, String topicId) {
    }

    /**
     * <pre>
     * Kafka AdminClient 内部配置
     * 用途：根据应用 Kafka Bootstrap Servers 创建可由 Spring 生命周期关闭的 AdminClient。
     * </pre>
     */
    @Configuration
    static class AdminClientConfiguration {
        @Bean(destroyMethod = "close")
        AdminClient taskControlKafkaAdminClient(
                @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
            return AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers));
        }
    }
}
