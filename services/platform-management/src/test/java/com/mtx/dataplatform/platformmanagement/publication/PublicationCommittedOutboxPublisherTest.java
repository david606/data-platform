package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class PublicationCommittedOutboxPublisherTest {

    @Mock
    private PublicationCommittedOutboxStore store;
    @Mock
    private KafkaTemplate<String, byte[]> kafka;
    @Mock
    private EventPayloadSchemaRegistry schemaRegistry;

    @Test
    void disabledPublisherDoesNotClaim() {
        PublicationCommittedOutboxPublisher publisher = new PublicationCommittedOutboxPublisher(
                store, kafka, schemaRegistry, false, Duration.ofSeconds(30), Duration.ofSeconds(10), 20,
                MeituanOdsDwdTriggerOutboxWriter.DEFAULT_TOPIC);
        publisher.publishPending();
        verify(store, never()).claimNext(any());
    }

    @Test
    void enabledPublisherClaimsWhenDue() {
        PublicationCommittedOutboxPublisher publisher = new PublicationCommittedOutboxPublisher(
                store, kafka, schemaRegistry, true, Duration.ofSeconds(30), Duration.ofSeconds(10), 20,
                MeituanOdsDwdTriggerOutboxWriter.DEFAULT_TOPIC);
        publisher.publishPending();
        verify(store).claimNext(Duration.ofSeconds(30));
    }
}
