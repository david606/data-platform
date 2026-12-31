package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.meituan-order-dwd.pipeline-id=203cdb3f-0a84-430a-9973-c227736524e2",
        "task-control.meituan-order-dwd.pipeline-version=v1"
})
class PublicationCommittedServiceIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void secondDeliveryOfSamePublicationDoesNotCreateSecondDwdTask() {
        String eventId = UUID.randomUUID().toString();
        String publicationId = "mt-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String odsTask = "ods" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String message = """
                {"eventId":"%s","eventType":"dataset.publication.committed","schemaVersion":1,
                 "correlationId":"%s","payload":{
                 "publicationId":"%s","datasetId":"dataset.example.meituan-order",
                 "datasetVersionId":"version-%s",
                 "odsRowRef":"ods-row://ods_meituan_order/%s/%s-attempt/1/1"}}
                """.formatted(eventId, publicationId, publicationId, publicationId, odsTask, odsTask);

        PublicationCommittedService service = new PublicationCommittedService(
                objectMapper, jdbc, transaction, taskExecutionService, null,
                "203cdb3f-0a84-430a-9973-c227736524e2", "v1");

        var first = service.process(message.getBytes(StandardCharsets.UTF_8));
        var second = service.process(message.getBytes(StandardCharsets.UTF_8));

        assertThat(first.disposition()).isEqualTo("TASK_CREATED");
        assertThat(second.disposition()).isEqualTo("DUPLICATE");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_publication_committed_inbox WHERE publication_id = ?",
                Integer.class, publicationId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_instance WHERE task_type = ?",
                Integer.class, PublicationCommittedService.DWD_TASK_TYPE))
                .isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_instance WHERE task_id = ?",
                Integer.class, first.taskId())).isEqualTo(1);
    }

    @Test
    void differentEventSamePublicationDoesNotCreateSecondTaskWhenInboxAlreadyTaskCreated() {
        String firstEventId = UUID.randomUUID().toString();
        String secondEventId = UUID.randomUUID().toString();
        String publicationId = "mt-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String odsTask = "ods" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        PublicationCommittedService service = newService();

        var first = service.process(message(firstEventId, publicationId, odsTask).getBytes(StandardCharsets.UTF_8));
        var second = service.process(message(secondEventId, publicationId, odsTask).getBytes(StandardCharsets.UTF_8));

        assertThat(first.disposition()).isEqualTo("TASK_CREATED");
        assertThat(second.disposition()).isEqualTo("DUPLICATE");
        assertThat(second.taskId()).isEqualTo(first.taskId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_publication_committed_inbox WHERE publication_id = ?",
                Integer.class, publicationId)).isEqualTo(1);
    }

    @Test
    void processingInboxWithEmptyTaskIdIsNotDuplicateAndDoesNotCreateTask() {
        String eventId = UUID.randomUUID().toString();
        String publicationId = "mt-it-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String odsTask = "ods" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        jdbc.update("""
                INSERT INTO task_publication_committed_inbox
                (event_id, message_sha256, publication_id, dataset_id, ods_row_ref,
                 task_id, disposition, received_at)
                VALUES (?, ?, ?, 'dataset.example.meituan-order', ?, NULL, 'PROCESSING', UTC_TIMESTAMP(6))
                """, UUID.randomUUID().toString(), "a".repeat(64), publicationId,
                "ods-row://ods_meituan_order/" + odsTask + "/" + odsTask + "-attempt/1/1");

        assertThatThrownBy(() -> newService().process(
                message(eventId, publicationId, odsTask).getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_INBOX_NOT_TERMINAL");
        assertThat(jdbc.queryForObject(
                "SELECT disposition FROM task_publication_committed_inbox WHERE publication_id = ?",
                String.class, publicationId)).isEqualTo("PROCESSING");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_execution_context_snapshot WHERE correlation_id = ?",
                Integer.class, publicationId)).isZero();
        assertThat(jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM task_instance i
                INNER JOIN task_publication_committed_inbox inbox ON inbox.task_id = i.task_id
                WHERE inbox.publication_id = ?
                """,
                Integer.class, publicationId)).isZero();
    }

    private PublicationCommittedService newService() {
        return new PublicationCommittedService(
                objectMapper, jdbc, transaction, taskExecutionService, null,
                "203cdb3f-0a84-430a-9973-c227736524e2", "v1");
    }

    private static String message(String eventId, String publicationId, String odsTask) {
        return """
                {"eventId":"%s","eventType":"dataset.publication.committed","schemaVersion":1,
                 "correlationId":"%s","payload":{
                 "publicationId":"%s","datasetId":"dataset.example.meituan-order",
                 "datasetVersionId":"version-%s",
                 "odsRowRef":"ods-row://ods_meituan_order/%s/%s-attempt/1/1"}}
                """.formatted(eventId, publicationId, publicationId, publicationId, odsTask, odsTask);
    }
}
