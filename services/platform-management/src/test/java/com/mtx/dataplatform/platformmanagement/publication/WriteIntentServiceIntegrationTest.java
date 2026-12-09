package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <pre>
 * Write Intent 创建集成测试
 * 用途：验证 Accepted Result 核验、幂等创建和 Pointer 预期快照持久化。
 * 1. 只允许 Task Control 已接受的 SUCCEEDED 结果创建 Intent。
 * 2. 创建时固定 Accepted Event、Worker 输出和 Published Pointer Revision。
 * 3. 重复请求返回原记录；幂等键内容冲突不得覆盖原记录。
 * </pre>
 */
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
/**
 * <pre>
 * Write Intent 创建集成测试
 * 用途：验证 Task Control Accepted Result 核验、Intent 幂等创建和 Pointer 快照持久化。
 * 1. 仅 SUCCEEDED Accepted Result 可以创建 Intent。
 * 2. 未接受结果、FAILED 结果和幂等键内容冲突必须被拒绝。
 * 3. 使用测试数据库验证 Intent 与初始状态审计的持久化结果。
 * </pre>
 */
class WriteIntentServiceIntegrationTest {

    private static final String RESULT_DIGEST =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String INPUT_DIGEST =
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Autowired
    private WriteIntentService writeIntentService;

    @Autowired
    private PublishedPointerRepository pointerRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private TaskControlAcceptedExecutionResultClient taskControlClient;

    private String datasetId;
    private WriteIntentService.CreateWriteIntentCommand command;

    @BeforeEach
    void prepareCommand() {
        datasetId = "intent-" + UUID.randomUUID().toString().replace("-", "");
        command = command(datasetId, "intent-key-1", "pipeline-v1");
        when(taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        )).thenReturn(Optional.of(acceptedResult("SUCCEEDED")));
    }

    @AfterEach
    void cleanFixtures() {
        if (datasetId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT'
                  AND aggregate_id IN (
                      SELECT write_intent_id FROM dataset_write_intent WHERE dataset_id = ?
                  )
                """, datasetId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE dataset_id = ?", datasetId);
    }

    /**
     * <pre>
     * 成功结果创建 Intent 并固定 Pointer 快照。
     * 同一请求再次提交时返回相同 Intent，且不重复访问 Task Control。
     * </pre>
     */
    @Test
    void shouldCreateIntentFromAcceptedSuccessAndReturnItForRetry() {
        WriteIntentService.WriteIntentResult first = writeIntentService.create(command);
        WriteIntentService.WriteIntentResult repeated = writeIntentService.create(command);

        assertThat(repeated).isEqualTo(first);
        assertThat(first.status()).isEqualTo("READY_TO_PUBLISH");
        assertThat(first.expectedPointerRevision()).isZero();
        assertThat(first.expectedDatasetVersionId()).isNull();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE write_intent_id = ?
                  AND accepted_event_id = ?
                  AND worker_output_manifest_ref = ?
                  AND worker_result_digest = UNHEX(?)
                  AND status = 'READY_TO_PUBLISH'
                """, Integer.class,
                first.writeIntentId(), command.eventId(),
                "manifest://worker/output/" + command.taskId(), RESULT_DIGEST)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT'
                  AND aggregate_id = ?
                  AND transition_no = 0
                  AND to_state = 'READY_TO_PUBLISH'
                """, Integer.class, first.writeIntentId())).isEqualTo(1);
        assertThat(pointerRepository.findByDatasetId(datasetId)).isPresent();
        verify(taskControlClient, times(1)).findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        );
    }

    /**
     * <pre>
     * FAILED Accepted Result 不得创建 Write Intent。
     * 失败执行事实保留在 Task Control，不在 Publication Control 降级或转换为可发布状态。
     * </pre>
     */
    @Test
    void shouldRejectFailedExecutionWithoutCreatingPointerOrIntent() {
        when(taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        )).thenReturn(Optional.of(acceptedResult("FAILED")));

        assertThatThrownBy(() -> writeIntentService.create(command))
                .isInstanceOf(WriteIntentService.ExecutionResultNotSucceededException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent WHERE dataset_id = ?
                """, Integer.class, datasetId)).isZero();
        assertThat(pointerRepository.findByDatasetId(datasetId)).isEmpty();
    }

    /**
     * <pre>
     * Accepted Result 尚未被 Task Control 接受时拒绝创建。
     * Task Control 的 404 语义不能被解释为执行成功或可继续发布。
     * </pre>
     */
    @Test
    void shouldRejectWhenAcceptedResultIsNotFound() {
        when(taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        )).thenReturn(Optional.empty());

        assertThatThrownBy(() -> writeIntentService.create(command))
                .isInstanceOf(WriteIntentService.AcceptedExecutionResultNotFoundException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent WHERE dataset_id = ?
                """, Integer.class, datasetId)).isZero();
        assertThat(pointerRepository.findByDatasetId(datasetId)).isEmpty();
    }

    /**
     * <pre>
     * 相同幂等键不能绑定不同请求内容。
     * 第二次请求被拒绝，原 Intent 仍保持不变。
     * </pre>
     */
    @Test
    void shouldRejectIdempotencyKeyReuseWithDifferentRequest() {
        WriteIntentService.WriteIntentResult created = writeIntentService.create(command);
        WriteIntentService.CreateWriteIntentCommand changed = command(datasetId, "intent-key-1", "pipeline-v2");

        assertThatThrownBy(() -> writeIntentService.create(changed))
                .isInstanceOf(WriteIntentService.IdempotencyConflictException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE dataset_id = ? AND write_intent_id = ?
                """, Integer.class, datasetId, created.writeIntentId())).isEqualTo(1);
    }

    private WriteIntentService.CreateWriteIntentCommand command(
            String dataset,
            String idempotencyKey,
            String pipelineVersion
    ) {
        return new WriteIntentService.CreateWriteIntentCommand(
                dataset,
                "task-" + dataset,
                "attempt-" + dataset,
                1,
                "event-" + dataset,
                "integration-test",
                idempotencyKey,
                "orders-pipeline",
                pipelineVersion,
                "manifest://input/" + dataset,
                INPUT_DIGEST,
                "orders-contract",
                "contract-v1",
                "orders-schema-v1",
                "integration-test"
        );
    }

    private AcceptedExecutionResult acceptedResult(String outcome) {
        return new AcceptedExecutionResult(
                command.taskId(),
                command.attemptId(),
                command.fencingToken(),
                command.eventId(),
                outcome,
                "manifest://worker/output/" + command.taskId(),
                RESULT_DIGEST,
                null,
                null,
                LocalDateTime.of(2026, 12, 9, 12, 0)
        );
    }
}
