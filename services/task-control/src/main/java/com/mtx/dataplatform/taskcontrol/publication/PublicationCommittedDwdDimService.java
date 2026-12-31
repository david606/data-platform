package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 将美团订单 DWD Publication COMMITTED 转为 {@code MEITUAN_ORDER_STATUS_DIM_TRANSFORM} 任务。
 *
 * <p><b>只实现 DWD → DIM 一段</b>：DIM → DWS 的任务创建仍为手工，不在本类范围内；
 * 本类也不推导 DIM → DWS 的 statDate。</p>
 *
 * <p><b>输入事实必须来自上游 Publication，不得重新推导</b>：{@code odsRowRef} 与
 * {@code inputManifestDigest} 直接取事件的 {@code odsRowRef} / {@code inputManifestDigest}，
 * 这两个值由 Platform Management 在 DWD 发布事务内从 {@code dataset_write_intent} 原样读出。
 * 因此「DWD 发布时登记的输入」与「DIM 任务使用的输入」是同一条事实。</p>
 *
 * <p><b>为什么 DIM 可以用 DWD 的输入（已核验执行器契约，非推断）</b>：
 * {@code MeituanOrderStatusDimExecutor} 只接受恰好一个输入，由 {@code OdsRowInputResolver}
 * 解析 {@code ods-row://ods_meituan_order/...} 并读取该 Claim 定位的一条 ODS 物理行；
 * 它只取 {@code raw_status} 与来源追溯字段，<b>不读任何 DWD 物理行或 DWD Manifest</b>。
 * 因此 DWD 发布的 {@code input_manifest_ref} 恰好就是 DIM 执行器可接受的输入。</p>
 *
 * <p><b>幂等身份是 {@code (下游任务类型, ods_row_ref)}，不是 Publication ID</b>：
 * 同一条 ODS 物理行只能产生一条维度行，因此同一个 {@code ods_row_ref} 被不同 DWD Publication
 * 引用时（重跑、补数、多次来源观测）只允许创建一个 DIM 任务。
 * {@code upstream_publication_id} 仅用于审计与追踪，不参与幂等判定。
 * 这与 DWS→ADS 的「一个 Publication 一个任务」是<b>刻意不同</b>的语义，两者各自独立建账本。</p>
 *
 * <p><b>事务边界（ACK 的前提）</b>：账本插入、{@code TaskExecutionService.createTask}
 * （Task/Attempt/上下文快照/执行请求 Outbox）、账本终态更新和消费重试账本确认在
 * <b>同一个数据库事务</b>内完成。任一步失败整体回滚，重试账本保持 PROCESSING，
 * 因此不会出现「任务已建但账本没终态」或「账本终态但任务不存在」的中间态，
 * 也不会在任务未成功创建时 ACK。</p>
 */
@Service
public class PublicationCommittedDwdDimService {

    static final String EVENT_TYPE = "dataset.publication.committed";

    /** 只接受 v3：v1 无摘要、v2 是统计窗口形态，三者不得互相解析。 */
    static final int SUPPORTED_SCHEMA_VERSION = 3;

    static final String DIM_TASK_TYPE = "MEITUAN_ORDER_STATUS_DIM_TRANSFORM";

    /** 上游数据集固定为美团订单 DWD：调用方不能通过事件正文替换数据集身份。 */
    static final String DWD_DATASET_ID = "dataset.example.dwd-meituan-order";

    /** DIM 执行器只接受 ods_meituan_order 一个表；不在白名单内的引用失败关闭。 */
    static final Set<String> ALLOWED_ODS_TABLES = Set.of("ods_meituan_order");

    static final String LEDGER_PROCESSING = "PROCESSING";
    static final String LEDGER_TASK_CREATED = "TASK_CREATED";

    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TaskExecutionService taskExecutionService;
    private final TaskExecutionConsumerRetryService retryService;
    private final String pipelineId;
    private final String pipelineVersion;

    public PublicationCommittedDwdDimService(
            ObjectMapper objectMapper,
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            TaskExecutionService taskExecutionService,
            TaskExecutionConsumerRetryService retryService,
            @Value("${task-control.meituan-dim.task-creation.pipeline-id:}") String pipelineId,
            @Value("${task-control.meituan-dim.task-creation.pipeline-version:v1}") String pipelineVersion) {
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.taskExecutionService = taskExecutionService;
        this.retryService = retryService;
        this.pipelineId = pipelineId;
        this.pipelineVersion = pipelineVersion;
    }

    public ProcessResult process(byte[] rawMessage) {
        return processInternal(rawMessage, null, 0L);
    }

    public ProcessResult processClaimed(
            byte[] rawMessage,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        Objects.requireNonNull(identity, "identity");
        if (claimToken < 1) {
            throw new IllegalArgumentException("claimToken must be positive");
        }
        return processInternal(rawMessage, identity, claimToken);
    }

    private ProcessResult processInternal(
            byte[] rawMessage,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        if (rawMessage == null || rawMessage.length == 0) {
            throw new IllegalArgumentException("event body is required");
        }
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(rawMessage);
        } catch (Exception exception) {
            throw new IllegalArgumentException("PUBLICATION_EVENT_INVALID_JSON", exception);
        }
        String eventId = text(envelope, "eventId");
        String eventType = text(envelope, "eventType");
        int schemaVersion = envelope.path("schemaVersion").asInt(-1);
        if (!EVENT_TYPE.equals(eventType) || schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            throw new IllegalArgumentException("PUBLICATION_EVENT_TYPE_OR_VERSION_UNSUPPORTED");
        }
        if (!isUuid(eventId)) {
            throw new IllegalArgumentException("eventId must be a UUID");
        }

        JsonNode payload = envelope.path("payload");
        String publicationId = text(payload, "publicationId");
        String datasetId = text(payload, "datasetId");
        String datasetVersionId = text(payload, "datasetVersionId");
        if (!DWD_DATASET_ID.equals(datasetId)) {
            throw new IllegalStateException("PUBLICATION_DATASET_NOT_MEITUAN_ORDER_DWD");
        }
        // 输入事实只接受上游给出的这两个字段，不接受其它推导来源。
        String odsRowRef = text(payload, "odsRowRef");
        String inputManifestDigest = text(payload, "inputManifestDigest").toLowerCase(Locale.ROOT);
        requireValidInput(odsRowRef, inputManifestDigest);
        requireDimRouteConfigured();

        String digest = sha256(rawMessage);
        ProcessResult duplicate = findExisting(eventId, digest, odsRowRef, identity, claimToken);
        if (duplicate != null) {
            return duplicate;
        }

        String correlationId = envelope.path("correlationId").isMissingNode()
                || envelope.path("correlationId").isNull()
                ? publicationId : envelope.path("correlationId").asText();
        if (!publicationId.equals(correlationId)) {
            // 需求要求 correlation_id 等于上游 publicationId；不一致说明事件被篡改或生产者有缺陷。
            throw new IllegalStateException("PUBLICATION_CORRELATION_ID_MISMATCH");
        }

        return transaction.execute(status -> {
            if (identity != null) {
                retryService.assertClaimCurrentInTransaction(identity, claimToken);
            }
            try {
                jdbc.update("""
                        INSERT INTO task_dim_downstream_creation
                        (downstream_task_type, ods_row_ref, input_manifest_digest,
                         upstream_publication_id, upstream_dataset_id, upstream_dataset_version_id,
                         event_id, message_sha256, disposition, received_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROCESSING', UTC_TIMESTAMP(6))
                        """, DIM_TASK_TYPE, odsRowRef, inputManifestDigest,
                        publicationId, datasetId, datasetVersionId, eventId, digest);
            } catch (DuplicateKeyException duplicateKey) {
                // 并发消费者已抢先写入：按终态判定，非终态一律不 ACK。
                return resolveInsertConflict(eventId, digest, odsRowRef, identity, claimToken, duplicateKey);
            }

            var command = new TaskExecutionService.TaskCreationCommand(
                    DIM_TASK_TYPE,
                    pipelineId,
                    pipelineVersion,
                    List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                            odsRowRef, inputManifestDigest)),
                    List.of(),
                    correlationId);
            TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(command);

            int updated = jdbc.update("""
                    UPDATE task_dim_downstream_creation
                    SET task_id = ?, disposition = ?, processed_at = UTC_TIMESTAMP(6)
                    WHERE downstream_task_type = ? AND ods_row_ref = ?
                      AND disposition = 'PROCESSING'
                    """, assignment.taskId(), LEDGER_TASK_CREATED, DIM_TASK_TYPE, odsRowRef);
            if (updated != 1) {
                // 账本未进入终态就不能 ACK：整体回滚，让重试重新判定。
                throw new IllegalStateException("PUBLICATION_DIM_LEDGER_NOT_TERMINAL");
            }
            // 重试账本确认放在最后一步，确保「任务已创建 + 账本已终态」之后才允许 ACK。
            if (identity != null) {
                retryService.markProcessedInTransaction(identity, claimToken);
            }
            return new ProcessResult(LEDGER_TASK_CREATED, assignment.taskId());
        });
    }

    /**
     * 已存在账本行时的判定。
     *
     * @return 已终态时返回 DUPLICATE；不存在时返回 {@code null} 表示可以继续建任务
     */
    private ProcessResult findExisting(
            String eventId,
            String digest,
            String odsRowRef,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        List<LedgerRow> byEvent = jdbc.query("""
                SELECT event_id, message_sha256, disposition, task_id
                FROM task_dim_downstream_creation
                WHERE event_id = ?
                """, (rs, rowNum) -> new LedgerRow(
                rs.getString("event_id"), rs.getString("message_sha256"),
                rs.getString("disposition"), rs.getString("task_id")), eventId);
        if (!byEvent.isEmpty()) {
            LedgerRow existing = byEvent.getFirst();
            if (!Objects.equals(existing.messageSha256(), digest)) {
                throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT");
            }
            return duplicateIfTerminal(existing, identity, claimToken);
        }

        List<LedgerRow> byIdentity = jdbc.query("""
                SELECT event_id, message_sha256, disposition, task_id
                FROM task_dim_downstream_creation
                WHERE downstream_task_type = ? AND ods_row_ref = ?
                """, (rs, rowNum) -> new LedgerRow(
                rs.getString("event_id"), rs.getString("message_sha256"),
                rs.getString("disposition"), rs.getString("task_id")), DIM_TASK_TYPE, odsRowRef);
        if (!byIdentity.isEmpty()) {
            // 同一条 ODS 行的另一个 Publication / eventId：只要账本已终态就是重复。
            // 这正是「同一 ods_row_ref 被不同 DWD Publication 引用时不重复建任务」的落点。
            return duplicateIfTerminal(byIdentity.getFirst(), identity, claimToken);
        }
        return null;
    }

    /**
     * 唯一键冲突后的判定。
     *
     * <p><b>为什么这里不加 {@code FOR UPDATE}</b>：INSERT 因唯一键冲突失败时，InnoDB 会在冲突的
     * 索引记录上留下共享锁；若随后再对这些记录请求排他锁，多个并发消费者会互相等待对方的
     * 共享锁升级，形成死锁（已在真实 MySQL 并发用例中复现）。这里改用一致性读：
     * 只读 disposition 与 task_id，不加锁。</p>
     *
     * <p>不加锁不会削弱正确性：读到终态行则按重复处理（重复 ACK 是幂等的）；
     * 读到非终态或读不到（赢家尚未提交）则失败关闭，由重试重新判定。
     * 两条路径都不会创建第二个任务。</p>
     */
    private ProcessResult resolveInsertConflict(
            String eventId,
            String digest,
            String odsRowRef,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken,
            DuplicateKeyException duplicateKey) {
        LedgerRow byEvent = null;
        try {
            byEvent = jdbc.queryForObject("""
                    SELECT event_id, message_sha256, disposition, task_id
                    FROM task_dim_downstream_creation
                    WHERE event_id = ?
                    """, (rs, rowNum) -> new LedgerRow(
                    rs.getString("event_id"), rs.getString("message_sha256"),
                    rs.getString("disposition"), rs.getString("task_id")), eventId);
        } catch (EmptyResultDataAccessException ignored) {
            // eventId 未被占用，冲突来自 (taskType, odsRowRef) 唯一键。
        }
        if (byEvent != null) {
            if (!Objects.equals(byEvent.messageSha256(), digest)) {
                throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT", duplicateKey);
            }
            return duplicateIfTerminal(byEvent, identity, claimToken);
        }

        List<LedgerRow> byIdentity = jdbc.query("""
                SELECT event_id, message_sha256, disposition, task_id
                FROM task_dim_downstream_creation
                WHERE downstream_task_type = ? AND ods_row_ref = ?
                """, (rs, rowNum) -> new LedgerRow(
                rs.getString("event_id"), rs.getString("message_sha256"),
                rs.getString("disposition"), rs.getString("task_id")), DIM_TASK_TYPE, odsRowRef);
        if (byIdentity.isEmpty()) {
            // 冲突行既不是本 eventId 也不是本 odsRowRef，或赢家尚未提交：
            // 都无法确认终态，只能失败关闭让重试重新判定。
            throw new IllegalStateException("PUBLICATION_DIM_LEDGER_NOT_TERMINAL", duplicateKey);
        }
        return duplicateIfTerminal(byIdentity.getFirst(), identity, claimToken);
    }

    /**
     * 只有 {@code TASK_CREATED} 且 taskId 非空才算成功幂等。
     *
     * <p>{@code PROCESSING} 意味着另一次消费正在进行（或上次中途崩溃）——
     * 既不能当作重复而 ACK，也不能再建一个任务，只能失败让重试重新判定。</p>
     *
     * <p><b>重试账本确认必须落在事务内</b>：本方法既可能从事务内（插入冲突路径）调用，
     * 也可能从事务外（预检查路径）调用。统一用 {@link TransactionTemplate} 包住，
     * 从事务内调用时按默认传播加入外层事务，从事务外调用时新开一个。</p>
     */
    private ProcessResult duplicateIfTerminal(
            LedgerRow existing,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        if (!LEDGER_TASK_CREATED.equals(existing.disposition())
                || existing.taskId() == null || existing.taskId().isBlank()) {
            throw new IllegalStateException("PUBLICATION_DIM_LEDGER_NOT_TERMINAL");
        }
        if (identity != null) {
            transaction.executeWithoutResult(status -> {
                retryService.assertClaimCurrentInTransaction(identity, claimToken);
                retryService.markProcessedInTransaction(identity, claimToken);
            });
        }
        return new ProcessResult("DUPLICATE", existing.taskId());
    }

    /**
     * 校验 DIM 输入：ODS 行引用符合既有 {@link OdsRowReference} 规则且表名在白名单内，
     * 摘要为 64 位小写十六进制。
     *
     * <p><b>为什么不断言摘要等于某一种具体值</b>：Worker 的 {@code OdsRowInputResolver}
     * 接受「ODS 行内容 SHA-256」<b>或</b>「{@code sha256(odsRowRef)} 身份钉」两种形态，
     * Dev 真实数据中两者都存在。若在此强制只允许其中一种，会把一条已被执行器接受的合法输入
     * 误判为非法，从而错误地拒绝一个本可成功执行的 DIM 任务。</p>
     */
    private static void requireValidInput(String odsRowRef, String inputManifestDigest) {
        try {
            OdsRowReference.parse(odsRowRef, ALLOWED_ODS_TABLES);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("PUBLICATION_DIM_ODS_ROW_REFERENCE_INVALID", exception);
        }
        if (!inputManifestDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException("PUBLICATION_DIM_INPUT_DIGEST_INVALID");
        }
    }

    private void requireDimRouteConfigured() {
        if (pipelineId == null || pipelineId.isBlank() || !isUuid(pipelineId)
                || pipelineVersion == null || !pipelineVersion.matches("v[1-9][0-9]{0,18}")) {
            throw new IllegalStateException("MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing or invalid field: " + field);
        }
        return value.asText();
    }

    private static boolean isUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record LedgerRow(String eventId, String messageSha256, String disposition, String taskId) {
    }

    public record ProcessResult(String disposition, String taskId) {
    }
}
