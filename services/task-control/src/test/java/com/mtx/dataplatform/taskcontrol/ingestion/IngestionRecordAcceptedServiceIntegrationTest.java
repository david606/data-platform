package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@ActiveProfiles("test")
@SpringBootTest(properties = "task-control.outbox.publisher.enabled=false")
class IngestionRecordAcceptedServiceIntegrationTest {
    private static final String PIPELINE_ID = "6f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
    private static final String RECORD_ID = "7f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;

    @Test
    void rollsBackInboxTaskAttemptContextAndOutboxWhenExecutionOutboxInsertFails() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String pipelineId = UUID.randomUUID().toString();
        String correlationId = "ingestion-atomicity-" + suffix;
        String taskType = "INGESTION_ATOMICITY_" + suffix.substring(0, 16);
        String constraintName = "chk_ingestion_atomicity_" + suffix.substring(0, 16);
        boolean constraintCreated = false;

        // 让失败发生在 Task、Attempt、上下文已写入之后的 Outbox INSERT，
        // 从而直接验证外层 Inbox 事务与 TaskExecutionService 的 REQUIRED 事务是否共享。
        jdbc.execute("""
                ALTER TABLE task_execution_request_outbox
                ADD CONSTRAINT %s CHECK (correlation_id NOT LIKE 'ingestion-atomicity-%%')
                """.formatted(constraintName));
        constraintCreated = true;
        try {
            IngestionSourceRoutes routes = new IngestionSourceRoutes();
            routes.setRoutes(Map.of("pos", new IngestionSourceRoutes.Route(
                    pipelineId, "v1", taskType)));
            PipelineVersionClient pipeline = mock(PipelineVersionClient.class);
            IngestionRecordAcceptedService service = new IngestionRecordAcceptedService(
                    new ObjectMapper(), jdbc, transaction, taskExecutionService, pipeline, routes);

            String message = """
                    {"eventId":"%s","eventType":"ingestion.record.accepted","schemaVersion":1,
                     "correlationId":"%s","payload":{
                     "ingestionRecordId":"%s","sourceId":"pos","sourceInstanceId":"store-01",
                     "sourceEventId":"atomicity-%s",
                     "payloadSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                     "rawPayloadRef":"ingestion-record/%s/raw-payload"}}
                    """.formatted(eventId, correlationId, recordId, suffix, recordId);

            assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOf(DataAccessException.class);

            assertThat(count("SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE event_id = ?", eventId)).isZero();
            assertThat(count("SELECT COUNT(*) FROM task_instance WHERE task_type = ?", taskType)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM task_attempt a
                    JOIN task_instance t ON t.task_id = a.task_id WHERE t.task_type = ?
                    """, Integer.class, taskType)).isZero();
            assertThat(count("SELECT COUNT(*) FROM task_execution_context_snapshot WHERE pipeline_id = ?",
                    pipelineId)).isZero();
            assertThat(count("SELECT COUNT(*) FROM task_execution_request_outbox WHERE correlation_id = ?",
                    correlationId)).isZero();
        } finally {
            if (constraintCreated) {
                jdbc.execute("ALTER TABLE task_execution_request_outbox DROP CHECK " + constraintName);
            }
            // 防御性清理：若断言本身失败，也不把测试数据留给后续用例。
            jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM task_execution_request_outbox WHERE correlation_id = ?", correlationId);
            jdbc.update("DELETE FROM task_execution_context_snapshot WHERE pipeline_id = ?", pipelineId);
            jdbc.update("DELETE FROM task_attempt WHERE task_id IN (SELECT task_id FROM task_instance WHERE task_type = ?)", taskType);
            jdbc.update("DELETE FROM task_instance WHERE task_type = ?", taskType);
        }
    }

    private int count(String sql, String value) {
        return jdbc.queryForObject(sql, Integer.class, value);
    }
}
