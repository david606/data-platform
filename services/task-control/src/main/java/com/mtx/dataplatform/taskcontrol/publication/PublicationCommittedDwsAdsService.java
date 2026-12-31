package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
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
import java.util.UUID;

/**
 * 将美团订单按日状态汇总（DWS）Publication COMMITTED 转为 {@code MEITUAN_ORDER_ADS_DAILY_METRIC} 任务。
 *
 * <p><b>本次只实现 DWS → ADS 一段</b>：DWD → DIM 与 DIM → DWS 的任务创建仍为手工，
 * 不在本类范围内，也不改变它们现有的触发与发布行为。</p>
 *
 * <p><b>输入事实必须来自上游 Publication，不得重新推导</b>：{@code inputRefs} 直接取事件的
 * {@code inputManifestRef} 与 {@code inputManifestDigest}，而这两个值由 Platform Management 在
 * DWS 发布事务内从 {@code dataset_write_intent} 原样读出。因此「DWS 发布时登记的输入」与
 * 「ADS 任务使用的输入」是同一条事实，不存在第二次推导或猜测。</p>
 *
 * <p><b>为什么还要再校验窗口</b>：事件来自网络，不能假定发送方正确。本类用既有
 * {@link DwsWindowReference} 规则重新解析 ref 并重算 version，只有与载荷摘要逐字相等才继续；
 * 日期非法、ref 非规范形态或摘要不符一律失败关闭（抛异常 → 不 ACK → 重试 → 死信），
 * 绝不创建一个注定被 Executor 拒绝的不完整任务。</p>
 *
 * <p><b>幂等身份是 {@code (下游任务类型, upstream_publication_id)}</b>，不是日期。
 * 同一天可以有多次 DWS Publication（重跑、补数），每次发布都必须得到自己的 ADS 任务；
 * 反过来，同一 Publication 的重复投递、Outbox 重发、并发消费与进程重启都只允许一个任务。
 * 账本 {@code task_publication_downstream_creation} 与 ODS→DWD 的
 * {@code task_publication_committed_inbox} 相互独立：后者绑定 ODS 行引用语义，
 * 强行扩展会让一条已验收链路的幂等含义随新链路漂移。</p>
 *
 * <p><b>事务边界（ACK 的前提）</b>：账本插入、{@code TaskExecutionService.createTask}
 * （Task/Attempt/上下文快照/执行请求 Outbox）、账本终态更新和消费重试账本确认在
 * <b>同一个数据库事务</b>内完成。任一步失败整体回滚，重试账本保持 PROCESSING，
 * 因此不会出现「任务已建但账本没终态」或「账本终态但任务不存在」的中间态，
 * 也不会在任务未成功创建时 ACK。</p>
 */
@Service
public class PublicationCommittedDwsAdsService {

    static final String EVENT_TYPE = "dataset.publication.committed";

    /** 只接受 v2：v1 是 ODS→DWD 的 {@code odsRowRef} 形态，两种载荷不得互相解析。 */
    static final int SUPPORTED_SCHEMA_VERSION = 2;

    static final String ADS_TASK_TYPE = "MEITUAN_ORDER_ADS_DAILY_METRIC";

    /** 上游数据集固定为 DWS：调用方不能通过事件正文替换数据集身份。 */
    static final String DWS_DATASET_ID = "dataset.example.dws-meituan-order-status-daily";

    static final String LEDGER_PROCESSING = "PROCESSING";
    static final String LEDGER_TASK_CREATED = "TASK_CREATED";

    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TaskExecutionService taskExecutionService;
    private final TaskExecutionConsumerRetryService retryService;
    private final String pipelineId;
    private final String pipelineVersion;

    public PublicationCommittedDwsAdsService(
            ObjectMapper objectMapper,
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            TaskExecutionService taskExecutionService,
            TaskExecutionConsumerRetryService retryService,
            @Value("${task-control.meituan-order-ads.pipeline-id:}") String pipelineId,
            @Value("${task-control.meituan-order-ads.pipeline-version:v1}") String pipelineVersion) {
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
        if (!DWS_DATASET_ID.equals(datasetId)) {
            throw new IllegalStateException("PUBLICATION_DATASET_NOT_MEITUAN_ORDER_DWS");
        }
        // 输入事实只接受上游给出的这两个字段，不接受其它推导来源。
        String inputManifestRef = text(payload, "inputManifestRef");
        String inputManifestDigest = text(payload, "inputManifestDigest").toLowerCase(Locale.ROOT);
        String windowVersion = requireValidWindow(inputManifestRef, inputManifestDigest);
        requireAdsRouteConfigured();

        String digest = sha256(rawMessage);
        ProcessResult duplicate = findExisting(eventId, digest, ADS_TASK_TYPE, publicationId,
                identity, claimToken);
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
                        INSERT INTO task_publication_downstream_creation
                        (downstream_task_type, upstream_publication_id, upstream_dataset_id,
                         upstream_dataset_version_id, event_id, message_sha256,
                         input_manifest_ref, input_manifest_digest, disposition, received_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROCESSING', UTC_TIMESTAMP(6))
                        """, ADS_TASK_TYPE, publicationId, datasetId, datasetVersionId,
                        eventId, digest, inputManifestRef, windowVersion);
            } catch (DuplicateKeyException duplicateKey) {
                // 并发消费者已抢先写入：按终态判定，非终态一律不 ACK。
                return resolveInsertConflict(eventId, digest, publicationId, identity, claimToken, duplicateKey);
            }

            var command = new TaskExecutionService.TaskCreationCommand(
                    ADS_TASK_TYPE,
                    pipelineId,
                    pipelineVersion,
                    List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                            inputManifestRef, windowVersion)),
                    List.of(),
                    correlationId);
            TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(command);

            int updated = jdbc.update("""
                    UPDATE task_publication_downstream_creation
                    SET task_id = ?, disposition = ?, processed_at = UTC_TIMESTAMP(6)
                    WHERE downstream_task_type = ? AND upstream_publication_id = ?
                      AND disposition = 'PROCESSING'
                    """, assignment.taskId(), LEDGER_TASK_CREATED, ADS_TASK_TYPE, publicationId);
            if (updated != 1) {
                // 账本未进入终态就不能 ACK：整体回滚，让重试重新判定。
                throw new IllegalStateException("PUBLICATION_DOWNSTREAM_LEDGER_NOT_TERMINAL");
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
            String taskType,
            String publicationId,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        List<LedgerRow> byEvent = jdbc.query("""
                SELECT event_id, message_sha256, disposition, task_id
                FROM task_publication_downstream_creation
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
                FROM task_publication_downstream_creation
                WHERE downstream_task_type = ? AND upstream_publication_id = ?
                """, (rs, rowNum) -> new LedgerRow(
                rs.getString("event_id"), rs.getString("message_sha256"),
                rs.getString("disposition"), rs.getString("task_id")), taskType, publicationId);
        if (!byIdentity.isEmpty()) {
            // 同一 Publication 的另一个 eventId：只要账本已终态就是重复投递。
            return duplicateIfTerminal(byIdentity.getFirst(), identity, claimToken);
        }
        return null;
    }

    private ProcessResult resolveInsertConflict(
            String eventId,
            String digest,
            String publicationId,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken,
            DuplicateKeyException duplicateKey) {
        LedgerRow byEvent = null;
        try {
            byEvent = jdbc.queryForObject("""
                    SELECT event_id, message_sha256, disposition, task_id
                    FROM task_publication_downstream_creation
                    WHERE event_id = ?
                    FOR UPDATE
                    """, (rs, rowNum) -> new LedgerRow(
                    rs.getString("event_id"), rs.getString("message_sha256"),
                    rs.getString("disposition"), rs.getString("task_id")), eventId);
        } catch (EmptyResultDataAccessException ignored) {
            // eventId 未被占用，冲突来自 (taskType, publicationId) 唯一键。
        }
        if (byEvent != null) {
            if (!Objects.equals(byEvent.messageSha256(), digest)) {
                throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT", duplicateKey);
            }
            return duplicateIfTerminal(byEvent, identity, claimToken);
        }

        List<LedgerRow> byIdentity = jdbc.query("""
                SELECT event_id, message_sha256, disposition, task_id
                FROM task_publication_downstream_creation
                WHERE downstream_task_type = ? AND upstream_publication_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new LedgerRow(
                rs.getString("event_id"), rs.getString("message_sha256"),
                rs.getString("disposition"), rs.getString("task_id")), ADS_TASK_TYPE, publicationId);
        if (byIdentity.isEmpty()) {
            // 冲突行既不是本 eventId 也不是本 Publication：说明约束被破坏，不能静默继续。
            throw duplicateKey;
        }
        return duplicateIfTerminal(byIdentity.getFirst(), identity, claimToken);
    }

    /**
     * 只有 {@code TASK_CREATED} 且 taskId 非空才算成功幂等。
     *
     * <p>{@code PROCESSING} 意味着另一次消费正在进行（或上次中途崩溃）——
     * 既不能当作重复而 ACK，也不能再建一个任务，只能失败让重试重新判定。</p>
     *
     * <p><b>重试账本确认必须落在事务内</b>：{@code markProcessedInTransaction} 要求当前存在
     * 实际事务，而本方法既可能从事务内（插入冲突路径）调用，也可能从事务外（预检查路径）调用。
     * 这里统一用 {@link TransactionTemplate} 包住，从事务内调用时按默认传播加入外层事务，
     * 从事务外调用时新开一个 —— 两种情况下「账本已终态」与「重试账本已确认」都原子提交。</p>
     */
    private ProcessResult duplicateIfTerminal(
            LedgerRow existing,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        if (!LEDGER_TASK_CREATED.equals(existing.disposition())
                || existing.taskId() == null || existing.taskId().isBlank()) {
            throw new IllegalStateException("PUBLICATION_DOWNSTREAM_LEDGER_NOT_TERMINAL");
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
     * 用既有 {@link DwsWindowReference} 规则校验窗口引用，并返回其规范化 version。
     *
     * <p>三重校验：ref 可解析（日期合法、形态规范）、ref 与规范化形态逐字相等、
     * 载荷摘要等于该窗口描述重算的摘要。任一条不成立即失败关闭。</p>
     */
    private static String requireValidWindow(String ref, String declaredDigest) {
        final DwsWindowReference window;
        try {
            window = DwsWindowReference.parse(ref);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("PUBLICATION_DWS_WINDOW_REFERENCE_INVALID", exception);
        }
        if (!window.ref().equals(ref)) {
            // 非规范形态（如多余空白）会让下游摘要计算口径与上游不一致。
            throw new IllegalStateException("PUBLICATION_DWS_WINDOW_REFERENCE_NOT_CANONICAL");
        }
        String expected = window.version();
        if (!expected.equals(declaredDigest)) {
            throw new IllegalStateException("PUBLICATION_DWS_WINDOW_DIGEST_MISMATCH");
        }
        return expected;
    }

    private void requireAdsRouteConfigured() {
        if (pipelineId == null || pipelineId.isBlank() || !isUuid(pipelineId)
                || pipelineVersion == null || !pipelineVersion.matches("v[1-9][0-9]{0,18}")) {
            throw new IllegalStateException("MEITUAN_ORDER_ADS_ROUTE_NOT_CONFIGURED");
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
