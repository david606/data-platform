package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Receives immutable execution authorizations and persists them before acknowledging Kafka.
 * Long-running execution is deliberately delegated to a later Worker Runner component.
 */
@Component
public class TaskExecutionRequestedKafkaConsumer {
    static final String TOPIC = "dp.task.execution-requested.v1";
    static final String GROUP = "worker-runtime.task-execution-requested";

    private final EventPayloadSchemaRegistry schemas;
    private final ObjectMapper objectMapper;
    private final ExecutionRequestRegistrationService registrations;

    public TaskExecutionRequestedKafkaConsumer(
            EventPayloadSchemaRegistry schemas, ObjectMapper objectMapper,
            ExecutionRequestRegistrationService registrations) {
        this.schemas = schemas;
        this.objectMapper = objectMapper;
        this.registrations = registrations;
    }

    @KafkaListener(topics = TOPIC, groupId = GROUP,
            containerFactory = "kafkaListenerContainerFactory")
    public void consume(ConsumerRecord<String, byte[]> record, Acknowledgment acknowledgment) {
        String eventId = null;
        try {
            var event = schemas.validate(new String(record.value(), StandardCharsets.UTF_8));
            eventId = event.eventId();
            validateHeaders(record, event.eventId(), event.eventType(),
                    event.schemaVersion(), event.correlationId());
            if (!"task.execution.requested".equals(event.eventType())
                    || !"task-control".equals(readText(event.payload(), "producer-placeholder", false))) {
                // Producer ownership is checked against the Envelope below; payload has no producer field.
                if (!"task.execution.requested".equals(event.eventType())) {
                    throw new InvalidExecutionRequestException("UNEXPECTED_EVENT_TYPE");
                }
            }
            if (!"task-control".equals(readEnvelopeProducer(record.value()))) {
                throw new InvalidExecutionRequestException("UNEXPECTED_EVENT_PRODUCER");
            }
            TaskExecutionRequestedPayload payload =
                    objectMapper.treeToValue(event.payload(), TaskExecutionRequestedPayload.class);
            if (record.key() == null || !record.key().equals(payload.taskId())) {
                throw new InvalidExecutionRequestException("KAFKA_KEY_TASK_ID_MISMATCH");
            }
            if (!("task/" + payload.taskId()).equals(event.subject())) {
                throw new InvalidExecutionRequestException("EVENT_SUBJECT_TASK_ID_MISMATCH");
            }
            var outcome = registrations.register(event.eventId(), event.eventType(),
                    event.schemaVersion(), event.correlationId(), record.topic(),
                    record.partition(), record.offset(), record.value(), payload);
            // Registration/Inbox transaction has committed before this acknowledgment.
            acknowledgment.acknowledge();
        } catch (EventPayloadSchemaRegistry.ContractValidationException
                 | InvalidExecutionRequestException exception) {
            registrations.quarantineInvalid(record.topic(), record.partition(), record.offset(),
                    eventId, safeCode(exception), record.value());
            // A deterministic poison record is acknowledged only after quarantine commits.
            acknowledgment.acknowledge();
        } catch (RuntimeException exception) {
            // Transient database, serialization infrastructure, or registry availability failures
            // must escape so the source offset remains uncommitted.
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("EXECUTION_REQUEST_CONSUMPTION_FAILED", exception);
        }
    }

    private static void validateHeaders(ConsumerRecord<String, byte[]> record,
                                        String eventId, String eventType,
                                        int schemaVersion, String correlationId) {
        requireSingleHeader(record, "eventId", eventId);
        requireSingleHeader(record, "eventType", eventType);
        requireSingleHeader(record, "schemaVersion", Integer.toString(schemaVersion));
        requireSingleHeader(record, "correlationId", correlationId);
        requireSingleHeader(record, "content-type", "application/json");
    }

    private static void requireSingleHeader(ConsumerRecord<String, byte[]> record,
                                            String name, String expected) {
        List<Header> headers = new java.util.ArrayList<>();
        record.headers().headers(name).forEach(headers::add);
        if (headers.size() != 1 || headers.getFirst().value() == null
                || !expected.equals(new String(headers.getFirst().value(), StandardCharsets.UTF_8))) {
            throw new InvalidExecutionRequestException("KAFKA_HEADER_" + name.toUpperCase().replace('-', '_') + "_MISMATCH");
        }
    }

    private String readEnvelopeProducer(byte[] bytes) {
        try {
            return objectMapper.readTree(bytes).path("producer").asText();
        } catch (Exception exception) {
            throw new InvalidExecutionRequestException("EVENT_ENVELOPE_INVALID");
        }
    }

    private static String readText(com.fasterxml.jackson.databind.JsonNode node, String field, boolean required) {
        return node.path(field).asText();
    }

    private static String safeCode(RuntimeException exception) {
        String message = exception.getMessage();
        return message != null && message.matches("[A-Z][A-Z0-9_.-]{0,127}")
                ? message : "INVALID_EXECUTION_REQUEST";
    }

    static final class InvalidExecutionRequestException extends RuntimeException {
        InvalidExecutionRequestException(String code) { super(code); }
    }
}
