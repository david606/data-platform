package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.platformmanagement.metadata.DatasetReadContractRegistryService;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointer;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * <pre>
 * Write Intent 创建服务
 * 用途：以 Task Control 已接受的成功执行结果为依据，建立不可替换执行身份的发布意图。
 * 1. 远程 Accepted Result 查询在本地事务外执行；Task Control 故障时创建操作失败关闭。
 * 2. 只接受 SUCCEEDED 结果，并把 Event ID、Worker 输出引用和摘要固定写入 Intent。
 * 3. 在本地事务中初始化并锁定 Published Pointer，记录创建时的 Revision 和当前版本。
 * 4. 相同幂等键及相同请求返回原 Intent；幂等键复用或执行身份复用但请求不同均拒绝。
 * 5. 本服务只创建 OPEN Intent；Manifest 登记和 Validation 由后续独立步骤完成。
 * </pre>
 */
@Service
public class WriteIntentService {

    /** 与 dataset_write_intent.idempotency_key 及审计列 command_id 的 VARCHAR(128) 上限对齐。 */
    static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final PublishedPointerRepository pointerRepository;
    private final TaskControlAcceptedExecutionResultClient taskControlClient;
    private final DatasetReadContractRegistryService contractRegistry;

    /**
     * <pre>
     * 构造 Write Intent 创建服务
     * 用途：注入 Publication Control 本地事务资源、Pointer 仓库和 Task Control 只读凭证客户端。
     * </pre>
     */
    public WriteIntentService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            PublishedPointerRepository pointerRepository,
            TaskControlAcceptedExecutionResultClient taskControlClient,
            DatasetReadContractRegistryService contractRegistry
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.pointerRepository = pointerRepository;
        this.taskControlClient = taskControlClient;
        this.contractRegistry = contractRegistry;
    }

    /**
     * <pre>
     * 创建或幂等返回 Write Intent。
     * 用途：按幂等键读取或创建 Intent；首次创建前核验 Task Control 凭证，重试时优先返回已存在记录。
     * 1. 先检查已存在的幂等记录，避免重试时依赖远程服务可用性。
     * 2. 首次创建前核验 Task Control 的 Accepted Result。
     * 3. 数据库唯一约束处理并发重复请求，冲突后重新读取并判定是否为同一请求。
     * </pre>
     */
    public WriteIntentResult create(CreateWriteIntentCommand command) {
        validate(command);
        byte[] requestHash = calculateRequestHash(command);

        Optional<WriteIntentResult> existing = findByIdempotencyKey(
                command.callerScope(), command.idempotencyKey()
        );
        if (existing.isPresent()) {
            return returnIfSameRequest(existing.get(), requestHash);
        }

        // Resolve the exact published version before creating a new binding; no latest/fallback lookup is allowed.
        contractRegistry.resolveForBinding(new DatasetReadContractIdentity(
                command.datasetId(), command.contractId(), command.contractVersion(),
                command.outputSchemaVersion(), command.contractDigest()
        ));

        AcceptedExecutionResult accepted = taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId()
        ).orElseThrow(() -> new AcceptedExecutionResultNotFoundException(command.eventId()));

        byte[] workerDigest = validateAcceptedResult(accepted, command);

        try {
            WriteIntentResult created = transactionTemplate.execute(status ->
                    createInTransaction(command, requestHash, accepted.outputManifestRef(), workerDigest)
            );
            if (created == null) {
                throw new IllegalStateException("Write Intent transaction produced no result");
            }
            return created;
        } catch (DuplicateKeyException duplicate) {
            Optional<WriteIntentResult> byKey = findByIdempotencyKey(
                    command.callerScope(), command.idempotencyKey()
            );
            if (byKey.isPresent()) {
                return returnIfSameRequest(byKey.get(), requestHash);
            }
            if (findByExecution(command.datasetId(), command.taskId(), command.attemptId()).isPresent()) {
                throw new ExecutionIdentityConflictException(command.taskId(), command.attemptId());
            }
            throw duplicate;
        }
    }

    /**
     * <pre>
     * 在 Publication Control 本地事务中创建 Intent。
     * 用途：在单个本地事务中固定 Pointer 快照、插入 Intent 并写入初始状态审计，不调用远程服务。
     * 1. Pointer 初始化与行锁保证 expected revision/current version 来自同一控制面快照。
     * 2. Intent、初始状态审计在同一事务提交，避免只有业务记录而没有审计事实。
     * 3. 不在事务内调用 Task Control 或其他远程服务。
     * </pre>
     */
    private WriteIntentResult createInTransaction(
            CreateWriteIntentCommand command,
            byte[] requestHash,
            String workerOutputManifestRef,
            byte[] workerDigest
    ) {
        pointerRepository.initialize(command.datasetId());
        PublishedPointer pointer = lockPointer(command.datasetId());

        String writeIntentId = UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    accepted_event_id, worker_output_manifest_ref, worker_result_digest,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version, contract_digest,
                    expected_pointer_revision, expected_dataset_version_id,
                    selected_validation_run_id, status, state_revision, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    ?, ?, ?,
                    ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, NULL, 'OPEN', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                writeIntentId,
                command.datasetId(),
                command.taskId(),
                command.attemptId(),
                command.fencingToken(),
                command.eventId(),
                workerOutputManifestRef,
                workerDigest,
                command.callerScope(),
                command.idempotencyKey(),
                requestHash,
                command.pipelineId(),
                command.pipelineVersion(),
                command.inputManifestRef(),
                HexFormat.of().parseHex(command.inputManifestDigest()),
                command.contractId(),
                command.contractVersion(),
                command.outputSchemaVersion(),
                HexFormat.of().parseHex(command.contractDigest()),
                pointer.pointerRevision(),
                pointer.currentDatasetVersionId()
        );

        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, correlation_id,
                    command_id, occurred_at
                ) VALUES (?, 'WRITE_INTENT', ?, 0, NULL, 'OPEN',
                          'WRITE_INTENT_CREATED', ?, ?, ?, UTC_TIMESTAMP(6))
                """,
                UUID.randomUUID().toString().replace("-", ""),
                writeIntentId,
                command.actorId(),
                command.taskId(),
                command.idempotencyKey()
        );

        Timestamp createdAt = jdbcTemplate.queryForObject(
                "SELECT created_at FROM dataset_write_intent WHERE write_intent_id = ?",
                Timestamp.class,
                writeIntentId
        );
        if (createdAt == null) {
            throw new IllegalStateException("created Write Intent has no created_at timestamp");
        }
        return new WriteIntentResult(
                writeIntentId,
                command.datasetId(),
                command.taskId(),
                command.attemptId(),
                command.fencingToken(),
                command.eventId(),
                pointer.pointerRevision(),
                pointer.currentDatasetVersionId(),
                "OPEN",
                createdAt.toLocalDateTime()
        );
    }

    /**
     * <pre>
     * 读取并锁定 Dataset 的 Published Pointer。
     * 用途：锁定 Dataset 当前 Pointer，确保记录的预期 Revision 与当前版本来自同一事务快照。
     * Pointer 的 Revision 与当前版本必须作为一个不可分割的预期快照写入 Intent。
     * </pre>
     */
    private PublishedPointer lockPointer(String datasetId) {
        List<PublishedPointer> rows = jdbcTemplate.query("""
                SELECT dataset_id, current_dataset_version_id, current_publication_id,
                       pointer_revision, updated_at
                FROM dataset_published_pointer
                WHERE dataset_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new PublishedPointer(
                        rs.getString("dataset_id"),
                        rs.getString("current_dataset_version_id"),
                        rs.getString("current_publication_id"),
                        rs.getLong("pointer_revision"),
                        rs.getTimestamp("updated_at").toLocalDateTime()
                ),
                datasetId
        );
        return rows.stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Published Pointer initialization failed"));
    }

    /**
     * <pre>
     * 校验远端 Accepted Result 的业务资格。
     * 用途：确认远端结果身份与请求一致，只允许 SUCCEEDED 结果及有效输出引用/摘要进入发布意图。
     * 1. 仅 SUCCEEDED 可以创建发布意图。
     * 2. Worker 输出引用和 64 位十六进制摘要必须存在且可解析。
     * 3. 结果身份由客户端按四元组精确核对，本方法再次确认 outcome 和输出字段。
     * </pre>
     */
    private byte[] validateAcceptedResult(
            AcceptedExecutionResult accepted,
            CreateWriteIntentCommand command
    ) {
        if (!Objects.equals(accepted.taskId(), command.taskId())
                || !Objects.equals(accepted.attemptId(), command.attemptId())
                || accepted.fencingToken() != command.fencingToken()
                || !Objects.equals(accepted.eventId(), command.eventId())) {
            throw new IllegalStateException("Accepted Result identity does not match the Write Intent request");
        }
        if (!"SUCCEEDED".equals(accepted.outcome())) {
            throw new ExecutionResultNotSucceededException(accepted.outcome());
        }
        if (accepted.outputManifestRef() == null || accepted.outputManifestRef().isBlank()) {
            throw new IllegalStateException("Accepted Result has no Worker output Manifest reference");
        }
        if (accepted.resultDigest() == null || !accepted.resultDigest().matches("[0-9a-fA-F]{64}")) {
            throw new IllegalStateException("Accepted Result has an invalid Worker result digest");
        }
        return HexFormat.of().parseHex(accepted.resultDigest());
    }

    /**
     * <pre>
     * 根据调用方作用域和幂等键读取已创建的 Intent。
     * 用途：按调用方作用域和幂等键查询既有 Intent，支持请求重试和冲突识别。
     * 该查询在远程凭证核验之前执行，使已成功请求的重试不依赖 Task Control 在线。
     * </pre>
     */
    private Optional<WriteIntentResult> findByIdempotencyKey(String callerScope, String idempotencyKey) {
        return queryIntent("""
                SELECT write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                       accepted_event_id, expected_pointer_revision, expected_dataset_version_id,
                       status, created_at, request_hash
                FROM dataset_write_intent
                WHERE caller_scope = ? AND idempotency_key = ?
                """, callerScope, idempotencyKey);
    }

    /**
     * <pre>
     * 按 Dataset/Task/Attempt 检查执行身份是否已绑定其他 Intent。
     * 用途：检查同一 Dataset/Task/Attempt 是否已经绑定 Intent，阻止通过更换幂等键重复创建。
     * 同一执行身份不能通过更换幂等键重复开启第二个发布意图。
     * </pre>
     */
    private Optional<WriteIntentResult> findByExecution(String datasetId, String taskId, String attemptId) {
        return queryIntent("""
                SELECT write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                       accepted_event_id, expected_pointer_revision, expected_dataset_version_id,
                       status, created_at, request_hash
                FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, datasetId, taskId, attemptId);
    }

    /**
     * <pre>
     * 查询并映射 Write Intent
     * 用途：执行调用方提供的受参数化 SQL，并将命中记录映射为服务层结果。
     * </pre>
     */
    private Optional<WriteIntentResult> queryIntent(String sql, Object... args) {
        return jdbcTemplate.query(sql, (rs, rowNum) -> new WriteIntentResult(
                        rs.getString("write_intent_id"),
                        rs.getString("dataset_id"),
                        rs.getString("task_id"),
                        rs.getString("attempt_id"),
                        rs.getLong("fencing_token"),
                        rs.getString("accepted_event_id"),
                        rs.getLong("expected_pointer_revision"),
                        rs.getString("expected_dataset_version_id"),
                        rs.getString("status"),
                        rs.getTimestamp("created_at").toLocalDateTime()
                ), args).stream().findFirst();
    }

    /**
     * <pre>
     * 校验重复请求的内容哈希。
     * 用途：比较已存请求摘要与本次请求摘要；不一致时拒绝复用幂等键。
     * 只有请求内容完全一致才返回原 Intent；相同幂等键不能被用于替换参数。
     * </pre>
     */
    private WriteIntentResult returnIfSameRequest(WriteIntentResult existing, byte[] requestHash) {
        byte[] storedHash = jdbcTemplate.queryForObject(
                "SELECT request_hash FROM dataset_write_intent WHERE write_intent_id = ?",
                byte[].class,
                existing.writeIntentId()
        );
        if (!MessageDigest.isEqual(storedHash, requestHash)) {
            throw new IdempotencyConflictException(existing.writeIntentId());
        }
        return existing;
    }

    /**
     * <pre>
     * 生成稳定的请求摘要。
     * 用途：按固定字段顺序生成 SHA-256 请求摘要，避免参数变化被误判为幂等重试。
     * 字段顺序固定，并使用 NUL 分隔，避免不同字段组合产生相同拼接文本。
     * </pre>
     */
    private byte[] calculateRequestHash(CreateWriteIntentCommand command) {
        String canonical = String.join(Character.toString(0),
                command.datasetId(),
                command.taskId(),
                command.attemptId(),
                Long.toString(command.fencingToken()),
                command.eventId(),
                command.callerScope(),
                command.idempotencyKey(),
                command.pipelineId(),
                command.pipelineVersion(),
                command.inputManifestRef(),
                command.inputManifestDigest().toLowerCase(),
                command.contractId(),
                command.contractVersion(),
                command.outputSchemaVersion(),
                command.contractDigest(),
                command.actorId()
        );
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /**
     * <pre>
     * 校验创建命令的必填字段和格式。
     * 用途：校验创建命令的必填身份、版本字段和摘要格式，在访问数据库前拒绝无效请求。
     * 幂等键必须非空且不超过 128 个字符；超长请求在进入查询和写事务前失败，不截断、不改写。
     * 数据库长度约束仍是最终边界；这里先给出稳定、可读的输入错误。
     * </pre>
     */
    private void validate(CreateWriteIntentCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.datasetId(), "datasetId");
        requireText(command.taskId(), "taskId");
        requireText(command.attemptId(), "attemptId");
        requireText(command.eventId(), "eventId");
        requireText(command.callerScope(), "callerScope");
        requireText(command.idempotencyKey(), "idempotencyKey");
        if (command.idempotencyKey().length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "idempotencyKey must be at most " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters");
        }
        requireText(command.pipelineId(), "pipelineId");
        requireText(command.pipelineVersion(), "pipelineVersion");
        requireText(command.inputManifestRef(), "inputManifestRef");
        requireText(command.contractId(), "contractId");
        requireText(command.contractVersion(), "contractVersion");
        requireText(command.outputSchemaVersion(), "outputSchemaVersion");
        if (command.contractDigest() == null || !command.contractDigest().matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("contractDigest must be a lowercase 64-character SHA-256 digest");
        }
        requireText(command.actorId(), "actorId");
        if (command.fencingToken() < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
        if (command.inputManifestDigest() == null
                || !command.inputManifestDigest().matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("inputManifestDigest must be a 64-character SHA-256 hex value");
        }
    }

    /**
     * <pre>
     * 校验必填文本
     * 用途：拒绝空白字段，避免无效标识进入请求摘要或控制面持久化。
     * </pre>
     */
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    /**
     * <pre>
     * Write Intent 创建命令
     * 用途：承载服务层创建意图所需的执行身份、幂等键和数据契约参数。
     * 1. Worker 输出引用和摘要不由调用方传入，必须从 Task Control Accepted Result 读取。
     * 2. 请求摘要覆盖会影响 Intent 语义的字段，用于阻止幂等键被替换参数复用。
     * </pre>
     */
    public record CreateWriteIntentCommand(
            String datasetId,
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String callerScope,
            String idempotencyKey,
            String pipelineId,
            String pipelineVersion,
            String inputManifestRef,
            String inputManifestDigest,
            String contractId,
            String contractVersion,
            String outputSchemaVersion,
            String contractDigest,
            String actorId
    ) {
    }

    /**
     * <pre>
     * Write Intent 创建结果
     * 用途：返回新建或幂等命中的 Intent 及创建时固定的 Pointer 快照。
     * </pre>
     */
    public record WriteIntentResult(
            String writeIntentId,
            String datasetId,
            String taskId,
            String attemptId,
            long fencingToken,
            String acceptedEventId,
            long expectedPointerRevision,
            String expectedDatasetVersionId,
            String status,
            LocalDateTime createdAt
    ) {
    }


    /**
     * <pre>
     * Accepted Result 未找到异常
     * 用途：表示 Task Control 没有返回与请求四元组完全匹配的已接受执行结果。
     * </pre>
     */
    public static class AcceptedExecutionResultNotFoundException extends RuntimeException {
        /**
         * <pre>
         * 构造 Accepted Result 未找到异常
         * 用途：保留未找到的 Event ID，便于定位缺少的权威执行凭证。
         * </pre>
         */
        public AcceptedExecutionResultNotFoundException(String eventId) {
            super("Accepted Execution Result not found: " + eventId);
        }
    }

    /**
     * <pre>
     * 执行结果不具备发布资格异常
     * 用途：阻止 FAILED 或其他非 SUCCEEDED 结果创建 Write Intent。
     * </pre>
     */
    public static class ExecutionResultNotSucceededException extends RuntimeException {
        /**
         * <pre>
         * 构造执行结果不具备发布资格异常
         * 用途：记录被拒绝的执行结果状态，说明创建 Intent 失败的业务原因。
         * </pre>
         */
        public ExecutionResultNotSucceededException(String outcome) {
            super("Only SUCCEEDED execution results can create a Write Intent; outcome=" + outcome);
        }
    }

    /**
     * <pre>
     * 幂等键内容冲突异常
     * 用途：表示同一调用方幂等键已绑定不同请求内容，拒绝覆盖原 Intent。
     * </pre>
     */
    public static class IdempotencyConflictException extends RuntimeException {
        /**
         * <pre>
         * 构造幂等键内容冲突异常
         * 用途：标识已经绑定其他请求内容的 Write Intent，阻止幂等键被覆盖复用。
         * </pre>
         */
        public IdempotencyConflictException(String writeIntentId) {
            super("Idempotency key is already bound to a different request: " + writeIntentId);
        }
    }

    /**
     * <pre>
     * 执行身份重复绑定异常
     * 用途：表示同一 Dataset/Task/Attempt 已绑定其他 Write Intent。
     * </pre>
     */
    public static class ExecutionIdentityConflictException extends RuntimeException {
        /**
         * <pre>
         * 构造执行身份重复绑定异常
         * 用途：标识已经绑定其他 Intent 的 Task/Attempt 身份。
         * </pre>
         */
        public ExecutionIdentityConflictException(String taskId, String attemptId) {
            super("Execution identity is already bound to another Write Intent: " + taskId + "/" + attemptId);
        }
    }
}
