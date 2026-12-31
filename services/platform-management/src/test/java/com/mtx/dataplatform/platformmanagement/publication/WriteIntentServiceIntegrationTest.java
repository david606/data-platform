package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.platformmanagement.metadata.DatasetReadContractRegistryService;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * <pre>
 * Write Intent 创建集成测试
 * 用途：验证 Accepted Result 核验、幂等创建和 Pointer 预期快照持久化。
 * 1. 只允许 Task Control 已接受的 SUCCEEDED 结果创建 Intent。
 * 2. 创建时固定 Accepted Event、Worker 输出和 Published Pointer Revision。
 * 3. 重复请求返回原记录；幂等键内容冲突不得覆盖原记录。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
@AutoConfigureMockMvc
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
    private DatasetReadContractRegistryService contractRegistry;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TaskControlAcceptedExecutionResultClient taskControlClient;

    private String datasetId;
    private WriteIntentService.CreateWriteIntentCommand command;

    /**


     * <pre>


     * 准备 Accepted Result 查询测试桩


     * 用途：为当前测试生成唯一执行身份，并配置 Task Control 客户端返回对应成功结果。


     * </pre>


     */


    @BeforeEach
    void prepareCommand() {
        datasetId = "intent-" + UUID.randomUUID().toString().replace("-", "");
        command = command(datasetId, "intent-key-1", "pipeline-v1");
        when(taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        )).thenReturn(Optional.of(acceptedResult("SUCCEEDED")));
    }

    /**


     * <pre>


     * 清理 Write Intent 测试夹具


     * 用途：删除本测试创建的状态审计、Pointer 和 Intent，保持测试数据隔离。


     * </pre>


     */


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
        jdbcTemplate.update("DELETE FROM dataset_read_contract_version WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_read_contract WHERE dataset_id = ?", datasetId);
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
        assertThat(first.status()).isEqualTo("OPEN");
        assertThat(first.expectedPointerRevision()).isZero();
        assertThat(first.expectedDatasetVersionId()).isNull();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE write_intent_id = ?
                  AND accepted_event_id = ?
                  AND worker_output_manifest_ref = ?
                  AND worker_result_digest = UNHEX(?)
                  AND contract_digest = UNHEX(?)
                  AND status = 'OPEN'
                """, Integer.class,
                first.writeIntentId(), command.eventId(),
                "manifest://worker/output/" + command.taskId(), RESULT_DIGEST, command.contractDigest())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT'
                  AND aggregate_id = ?
                  AND transition_no = 0
                  AND from_state IS NULL AND to_state = 'OPEN'
                  AND reason_code = 'WRITE_INTENT_CREATED'
                """, Integer.class, first.writeIntentId())).isEqualTo(1);
        assertThat(pointerRepository.findByDatasetId(datasetId)).isPresent();
        verify(taskControlClient, times(1)).findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        );
    }

    /**
     * <pre>
     * 同一 Dataset/Task/Attempt 并发创建只落一条 Intent。
     * 唯一约束冲突后必须回读原记录，不得插入第二条。
     * </pre>
     */
    @Test
    void concurrentSameExecutionCreatesExactlyOneIntent() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<WriteIntentService.WriteIntentResult> first = executor.submit(() -> {
                awaitStart(start);
                return writeIntentService.create(command);
            });
            Future<WriteIntentService.WriteIntentResult> second = executor.submit(() -> {
                awaitStart(start);
                return writeIntentService.create(command);
            });
            start.countDown();
            WriteIntentService.WriteIntentResult left = first.get(15, TimeUnit.SECONDS);
            WriteIntentService.WriteIntentResult right = second.get(15, TimeUnit.SECONDS);
            assertThat(left.writeIntentId()).isEqualTo(right.writeIntentId());
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM dataset_write_intent
                    WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                    """, Integer.class, command.datasetId(), command.taskId(), command.attemptId()))
                    .isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private static void awaitStart(CountDownLatch start) {
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("start latch timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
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

    private String publishedContractDigest(String dataset) {
        var field = new FieldDefinition("field.order-id", "orderNumber",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", "b".repeat(64), Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, Set.of(QueryCapability.FilterOperator.EQUALS))));
        var compatibility = new DatasetReadContract.CompatibilityDeclaration(
                "STRICT", "No implicit coercion in V1");
        var placeholder = new DatasetReadContractIdentity(
                dataset, "orders-contract", "contract-v1", "orders-schema-v1", "0".repeat(64));
        var draft = new DatasetReadContract(placeholder, DatasetReadContract.Status.DRAFT,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability), compatibility);
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        var contract = new DatasetReadContract(new DatasetReadContractIdentity(
                dataset, "orders-contract", "contract-v1", "orders-schema-v1", digest),
                DatasetReadContract.Status.DRAFT, draft.digestProfile(), draft.logicalObjects(),
                draft.queryCapabilities(), draft.compatibility());
        contractRegistry.registerDraft(contract);
        contractRegistry.publish(contract.identity());
        return digest;
    }

    /**
     * <pre>
     * 核验 Write Intent 身份列已放宽到 128，且唯一索引列序未变。
     * attemptId 可以经现有创建流程写入并读回。
     * </pre>
     */
    @Test
    void persists128CharacterAttemptIdentityAndKeepsTheUniqueKey() {
        List<IdentityColumn> columns = jdbcTemplate.query("""
                SELECT COLUMN_NAME, CHARACTER_MAXIMUM_LENGTH, IS_NULLABLE,
                       CHARACTER_SET_NAME, COLLATION_NAME
                FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'dataset_write_intent'
                  AND COLUMN_NAME IN ('task_id', 'attempt_id')
                ORDER BY COLUMN_NAME
                """, (rs, rowNum) -> new IdentityColumn(
                rs.getString("COLUMN_NAME"),
                rs.getInt("CHARACTER_MAXIMUM_LENGTH"),
                rs.getString("IS_NULLABLE"),
                rs.getString("CHARACTER_SET_NAME"),
                rs.getString("COLLATION_NAME")));
        assertThat(columns).containsExactly(
                new IdentityColumn("attempt_id", 128, "NO", "ascii", "ascii_bin"),
                new IdentityColumn("task_id", 128, "NO", "ascii", "ascii_bin"));
        assertThat(jdbcTemplate.queryForList("""
                SELECT COLUMN_NAME
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'dataset_write_intent'
                  AND INDEX_NAME = 'uq_intent_dataset_task_attempt'
                ORDER BY SEQ_IN_INDEX
                """, String.class)).containsExactly("dataset_id", "task_id", "attempt_id");

        String taskId = "task-128";
        String attemptId = "a".repeat(128);
        WriteIntentService.CreateWriteIntentCommand longIdentity = new WriteIntentService.CreateWriteIntentCommand(
                command.datasetId(), taskId, attemptId, command.fencingToken(),
                "event-long-identity", command.callerScope(), "intent-key-long",
                command.pipelineId(), command.pipelineVersion(), command.inputManifestRef(),
                command.inputManifestDigest(), command.contractId(), command.contractVersion(),
                command.outputSchemaVersion(), command.contractDigest(), command.actorId());
        when(taskControlClient.findAccepted(taskId, attemptId, longIdentity.fencingToken(), longIdentity.eventId()))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        taskId, attemptId, longIdentity.fencingToken(), longIdentity.eventId(),
                        "SUCCEEDED", "manifest://worker/output/" + taskId, RESULT_DIGEST,
                        null, null, LocalDateTime.of(2026, 12, 9, 12, 0))));

        WriteIntentService.WriteIntentResult created = writeIntentService.create(longIdentity);

        assertThat(created.taskId()).isEqualTo(taskId);
        assertThat(created.attemptId()).isEqualTo(attemptId);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT task_id FROM dataset_write_intent
                WHERE write_intent_id = ? AND attempt_id = ?
                """, String.class, created.writeIntentId(), attemptId)).isEqualTo(taskId);

        WriteIntentService.CreateWriteIntentCommand duplicateIdentity = new WriteIntentService.CreateWriteIntentCommand(
                longIdentity.datasetId(), taskId, attemptId, longIdentity.fencingToken(),
                "event-long-identity-2", longIdentity.callerScope(), "intent-key-long-2",
                longIdentity.pipelineId(), longIdentity.pipelineVersion(), longIdentity.inputManifestRef(),
                longIdentity.inputManifestDigest(), longIdentity.contractId(), longIdentity.contractVersion(),
                longIdentity.outputSchemaVersion(), longIdentity.contractDigest(), longIdentity.actorId());
        when(taskControlClient.findAccepted(
                taskId, attemptId, duplicateIdentity.fencingToken(), duplicateIdentity.eventId()
        )).thenReturn(Optional.of(new AcceptedExecutionResult(
                taskId, attemptId, duplicateIdentity.fencingToken(), duplicateIdentity.eventId(),
                "SUCCEEDED", "manifest://worker/output/" + taskId, RESULT_DIGEST,
                null, null, LocalDateTime.of(2026, 12, 9, 12, 0))));
        assertThatThrownBy(() -> writeIntentService.create(duplicateIdentity))
                .isInstanceOf(WriteIntentService.ExecutionIdentityConflictException.class);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, Integer.class, command.datasetId(), taskId, attemptId)).isEqualTo(1);
    }

    @Test
    void persists128CharacterTaskIdIntoTransitionCorrelationId() {
        String taskId = "t".repeat(128);
        String attemptId = "attempt-t128";
        WriteIntentService.CreateWriteIntentCommand longTask = new WriteIntentService.CreateWriteIntentCommand(
                command.datasetId(), taskId, attemptId, command.fencingToken(),
                "evt-" + datasetId, command.callerScope(), "idem-t128",
                command.pipelineId(), command.pipelineVersion(), command.inputManifestRef(),
                command.inputManifestDigest(), command.contractId(), command.contractVersion(),
                command.outputSchemaVersion(), command.contractDigest(), command.actorId());
        when(taskControlClient.findAccepted(taskId, attemptId, longTask.fencingToken(), longTask.eventId()))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        taskId, attemptId, longTask.fencingToken(), longTask.eventId(),
                        "SUCCEEDED", "manifest://worker/output/task-128", RESULT_DIGEST,
                        null, null, LocalDateTime.of(2026, 12, 9, 12, 0))));

        WriteIntentService.WriteIntentResult created = writeIntentService.create(longTask);

        assertThat(created.taskId()).isEqualTo(taskId);
        assertThat(created.attemptId()).isEqualTo(attemptId);
        assertThat(jdbcTemplate.queryForMap("""
                SELECT task_id, attempt_id FROM dataset_write_intent WHERE write_intent_id = ?
                """, created.writeIntentId())).containsExactly(
                Map.entry("task_id", taskId),
                Map.entry("attempt_id", attemptId));
        String correlationId = jdbcTemplate.queryForObject("""
                SELECT correlation_id FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND reason_code = 'WRITE_INTENT_CREATED'
                """, String.class, created.writeIntentId());
        assertThat(correlationId).isEqualTo(taskId).hasSize(128);
    }

    /**
     * <pre>
     * 核验 V14 后 command_id 列定义、索引，以及短值和 NULL 仍可按原样保存。
     * 用途：确认审计列已放宽到 128，且没有把 command_id 改成唯一幂等键。
     * </pre>
     */
    @Test
    void widensCommandIdTo128AndKeepsShortAndNullAuditValues() {
        IdentityColumn commandId = jdbcTemplate.queryForObject("""
                SELECT COLUMN_NAME, CHARACTER_MAXIMUM_LENGTH, IS_NULLABLE,
                       CHARACTER_SET_NAME, COLLATION_NAME
                FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'dataset_publication_state_transition'
                  AND COLUMN_NAME = 'command_id'
                """, (rs, rowNum) -> new IdentityColumn(
                rs.getString("COLUMN_NAME"),
                rs.getInt("CHARACTER_MAXIMUM_LENGTH"),
                rs.getString("IS_NULLABLE"),
                rs.getString("CHARACTER_SET_NAME"),
                rs.getString("COLLATION_NAME")));
        assertThat(commandId).isEqualTo(new IdentityColumn("command_id", 128, "YES", "ascii", "ascii_bin"));
        assertThat(jdbcTemplate.queryForList("""
                SELECT COLUMN_NAME
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'dataset_publication_state_transition'
                  AND INDEX_NAME = 'idx_transition_command'
                ORDER BY SEQ_IN_INDEX
                """, String.class)).containsExactly("command_id");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT NON_UNIQUE
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'dataset_publication_state_transition'
                  AND INDEX_NAME = 'idx_transition_command'
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM flyway_schema_history
                WHERE version = '14' AND success = 1
                """, Integer.class)).isEqualTo(1);

        String shortTransitionId = UUID.randomUUID().toString().replace("-", "");
        String nullTransitionId = UUID.randomUUID().toString().replace("-", "");
        String shortAggregateId = "short-" + shortTransitionId.substring(0, 20);
        String nullAggregateId = "null-" + nullTransitionId.substring(0, 20);
        try {
            jdbcTemplate.update("""
                    INSERT INTO dataset_publication_state_transition (
                        transition_id, aggregate_type, aggregate_id, transition_no,
                        from_state, to_state, reason_code, actor_id, correlation_id,
                        command_id, occurred_at
                    ) VALUES (?, 'WRITE_INTENT', ?, 0, NULL, 'OPEN',
                              'WRITE_INTENT_CREATED', 'schema-test', 'schema-test',
                              ?, UTC_TIMESTAMP(6))
                    """, shortTransitionId, shortAggregateId, "intent-key-1");
            jdbcTemplate.update("""
                    INSERT INTO dataset_publication_state_transition (
                        transition_id, aggregate_type, aggregate_id, transition_no,
                        from_state, to_state, reason_code, actor_id, correlation_id,
                        command_id, occurred_at
                    ) VALUES (?, 'WRITE_INTENT', ?, 0, NULL, 'OPEN',
                              'WRITE_INTENT_CREATED', 'schema-test', 'schema-test',
                              NULL, UTC_TIMESTAMP(6))
                    """, nullTransitionId, nullAggregateId);

            assertThat(jdbcTemplate.queryForObject("""
                    SELECT command_id FROM dataset_publication_state_transition
                    WHERE transition_id = ?
                    """, String.class, shortTransitionId)).isEqualTo("intent-key-1");
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT command_id FROM dataset_publication_state_transition
                    WHERE transition_id = ?
                    """, String.class, nullTransitionId)).isNull();
        } finally {
            jdbcTemplate.update(
                    "DELETE FROM dataset_publication_state_transition WHERE transition_id IN (?, ?)",
                    shortTransitionId, nullTransitionId);
        }
    }

    /**
     * <pre>
     * 85 字符幂等键按 05E 结构创建 Intent，并把完整原始键写入 command_id。
     * </pre>
     */
    @Test
    void persists85CharacterOdsIdempotencyKeyIntoTransitionCommandId() {
        String idempotencyKey = odsPublicationIdempotencyKey();
        assertThat(idempotencyKey).hasSize(85);
        WriteIntentService.CreateWriteIntentCommand longKey = command(datasetId, idempotencyKey, "pipeline-v1");

        WriteIntentService.WriteIntentResult created = writeIntentService.create(longKey);

        assertThat(created.status()).isEqualTo("OPEN");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT idempotency_key FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, created.writeIntentId())).isEqualTo(idempotencyKey);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT command_id FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND reason_code = 'WRITE_INTENT_CREATED'
                """, String.class, created.writeIntentId())).isEqualTo(idempotencyKey).hasSize(85);
    }

    /**
     * <pre>
     * 128 字符幂等键可以创建 Intent，并完整读回 command_id。
     * </pre>
     */
    @Test
    void persists128CharacterIdempotencyKeyIntoTransitionCommandId() {
        String idempotencyKey = paddedKey("k128-", 128);
        WriteIntentService.CreateWriteIntentCommand longKey = command(datasetId, idempotencyKey, "pipeline-v1");

        WriteIntentService.WriteIntentResult created = writeIntentService.create(longKey);

        assertThat(created.status()).isEqualTo("OPEN");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT command_id FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND reason_code = 'WRITE_INTENT_CREATED'
                """, String.class, created.writeIntentId())).isEqualTo(idempotencyKey).hasSize(128);
    }

    /**
     * <pre>
     * 同一 85 字符幂等键和相同请求重试时返回原 Intent，不新增状态迁移。
     * </pre>
     */
    @Test
    void returnsOriginalIntentWhenRetryingSame85CharacterIdempotencyKey() {
        String idempotencyKey = odsPublicationIdempotencyKey();
        WriteIntentService.CreateWriteIntentCommand longKey = command(datasetId, idempotencyKey, "pipeline-v1");

        WriteIntentService.WriteIntentResult first = writeIntentService.create(longKey);
        WriteIntentService.WriteIntentResult repeated = writeIntentService.create(longKey);

        assertThat(repeated).isEqualTo(first);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent WHERE dataset_id = ?
                """, Integer.class, datasetId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                """, Integer.class, first.writeIntentId())).isEqualTo(1);
        verify(taskControlClient, times(1)).findAccepted(
                longKey.taskId(), longKey.attemptId(), longKey.fencingToken(), longKey.eventId());
    }

    /**
     * <pre>
     * 同一 85 字符幂等键绑定不同请求内容时，继续返回既有幂等冲突，不新增 transition。
     * </pre>
     */
    @Test
    void rejects85CharacterIdempotencyKeyReuseWithDifferentRequest() {
        String idempotencyKey = odsPublicationIdempotencyKey();
        WriteIntentService.CreateWriteIntentCommand original = command(datasetId, idempotencyKey, "pipeline-v1");
        WriteIntentService.WriteIntentResult created = writeIntentService.create(original);
        WriteIntentService.CreateWriteIntentCommand changed = command(datasetId, idempotencyKey, "pipeline-v2");

        assertThatThrownBy(() -> writeIntentService.create(changed))
                .isInstanceOf(WriteIntentService.IdempotencyConflictException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE dataset_id = ? AND write_intent_id = ?
                """, Integer.class, datasetId, created.writeIntentId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                """, Integer.class, created.writeIntentId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT command_id FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND reason_code = 'WRITE_INTENT_CREATED'
                """, String.class, created.writeIntentId())).isEqualTo(idempotencyKey);
    }

    /**
     * <pre>
     * 129 字符幂等键必须在写事务前拒绝，HTTP 映射为 400，且不留下 Intent 或 transition。
     * </pre>
     */
    @Test
    void rejects129CharacterIdempotencyKeyBeforePersistenceAndReturnsHttp400() throws Exception {
        String idempotencyKey = paddedKey("k129-", 129);
        WriteIntentService.CreateWriteIntentCommand tooLong = command(datasetId, idempotencyKey, "pipeline-v1");

        assertThatThrownBy(() -> writeIntentService.create(tooLong))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("idempotencyKey must be at most 128 characters");
        verify(taskControlClient, times(0)).findAccepted(
                tooLong.taskId(), tooLong.attemptId(), tooLong.fencingToken(), tooLong.eventId());

        mockMvc.perform(post("/internal/write-intents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(writeIntentRequestJson(tooLong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WRITE_INTENT"))
                .andExpect(jsonPath("$.message").value("idempotencyKey must be at most 128 characters"));

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent WHERE dataset_id = ?
                """, Integer.class, datasetId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT'
                  AND command_id = ?
                """, Integer.class, idempotencyKey)).isZero();
        assertThat(pointerRepository.findByDatasetId(datasetId)).isEmpty();
    }

    private record IdentityColumn(
            String name, int maximumLength, String nullable, String characterSet, String collation
    ) {
    }

    @Test
    void shouldRejectUnknownOrMismatchedContractBeforeCallingTaskControl() {
        var invalid = new WriteIntentService.CreateWriteIntentCommand(
                command.datasetId(), command.taskId(), command.attemptId(), command.fencingToken(),
                command.eventId(), command.callerScope(), command.idempotencyKey(), command.pipelineId(),
                command.pipelineVersion(), command.inputManifestRef(), command.inputManifestDigest(),
                command.contractId(), command.contractVersion(), command.outputSchemaVersion(),
                "f".repeat(64), command.actorId());

        assertThatThrownBy(() -> writeIntentService.create(invalid))
                .isInstanceOf(DatasetReadContractRegistryService.ContractDigestMismatchException.class);
        verify(taskControlClient, times(0)).findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_write_intent WHERE dataset_id = ?",
                Integer.class, datasetId)).isZero();
    }

    /**
     * <pre>
     * 构造 Write Intent 测试命令
     * 用途：使用当前 Dataset 标识生成稳定的 Task/Attempt/Event 身份，并填充固定输入契约字段。
     * </pre>
     */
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
                publishedContractDigest(dataset),
                "integration-test"
        );
    }

    /**
     * <pre>
     * 构造 Task Control Accepted Result 测试响应
     * 用途：按当前测试命令构造身份完全匹配的成功或失败结果事实。
     * </pre>
     */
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

    /**
     * <pre>
     * 构造与 05E 相同结构的 85 字符幂等键
     * 用途：ods-poc-publication- 前缀加上两个 32 字符身份，覆盖正式 Publication 默认键长度。
     * </pre>
     */
    private static String odsPublicationIdempotencyKey() {
        return "ods-poc-publication-"
                + UUID.randomUUID().toString().replace("-", "")
                + "-"
                + UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * <pre>
     * 构造指定长度的幂等键
     * 用途：生成带唯一前缀的定长键，避免测试之间互相占用同一幂等身份。
     * </pre>
     */
    private static String paddedKey(String prefix, int length) {
        String uniquePrefix = prefix + UUID.randomUUID().toString().replace("-", "");
        if (uniquePrefix.length() > length) {
            throw new IllegalArgumentException("prefix is longer than requested key length");
        }
        return uniquePrefix + "x".repeat(length - uniquePrefix.length());
    }

    /**
     * <pre>
     * 构造 Write Intent HTTP 请求正文
     * 用途：把服务层命令映射为内部创建接口 JSON，供长度校验的 HTTP 400 断言使用。
     * </pre>
     */
    private static String writeIntentRequestJson(WriteIntentService.CreateWriteIntentCommand command) {
        return """
                {
                  "datasetId":"%s",
                  "taskId":"%s",
                  "attemptId":"%s",
                  "fencingToken":%d,
                  "eventId":"%s",
                  "callerScope":"%s",
                  "idempotencyKey":"%s",
                  "pipelineId":"%s",
                  "pipelineVersion":"%s",
                  "inputManifestRef":"%s",
                  "inputManifestDigest":"%s",
                  "contractId":"%s",
                  "contractVersion":"%s",
                  "outputSchemaVersion":"%s",
                  "contractDigest":"%s",
                  "actorId":"%s"
                }
                """.formatted(
                command.datasetId(),
                command.taskId(),
                command.attemptId(),
                command.fencingToken(),
                command.eventId(),
                command.callerScope(),
                command.idempotencyKey(),
                command.pipelineId(),
                command.pipelineVersion(),
                command.inputManifestRef(),
                command.inputManifestDigest(),
                command.contractId(),
                command.contractVersion(),
                command.outputSchemaVersion(),
                command.contractDigest(),
                command.actorId()
        );
    }
}
