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

/** Resolves Kafka's physical record identity; topic name alone is not stable across recreation. */
@Component
public class KafkaRecordIdentityResolver {

    private final AdminClient adminClient;
    private final Duration timeout;

    public KafkaRecordIdentityResolver(AdminClient adminClient,
            @Value("${task-control.kafka.metadata-timeout:5s}") Duration timeout) {
        this.adminClient = adminClient;
        this.timeout = timeout;
    }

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

    public record KafkaPhysicalIdentity(String clusterId, String topicId) {
    }

    @Configuration
    static class AdminClientConfiguration {
        @Bean(destroyMethod = "close")
        AdminClient taskControlKafkaAdminClient(
                @Value("${spring.kafka.bootstrap-servers}") String bootstrapServers) {
            return AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers));
        }
    }
}
