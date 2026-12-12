package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver.ResolvedOutputManifest;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * <pre>
 * Output Manifest 不可变登记服务
 * 用途：验证 Worker 已接受的输出清单，并在单个 Publication Control 本地事务中完成登记与 Intent 状态推进。
 * 1. Write Intent、Task Control 和 Resolver 预检均在 MySQL 事务外执行，避免跨服务/存储调用占用数据库事务。
 * 2. 只接受 Intent 固定的 manifestRef、SUCCEEDED Accepted Result 和完全匹配的 Task/Attempt/Fencing Token。
 * 3. manifestDigest 针对 Resolver 返回的原始正文 bytes 计算 SHA-256，不重新序列化 JSON。
 * 4. 主记录、全部成员、状态迁移审计和 OUTPUT_REGISTERED 状态在同一 MySQL 事务提交。
 * 5. 已登记内容不可替换；相同正文重试幂等返回，不同内容返回 MANIFEST_IMMUTABLE_CONFLICT。
 * 6. 不执行 Validation、不创建 Dataset Version/Publication、不修改 Published Pointer，也不访问 Doris。
 * </pre>
 */
@Service
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public class ManifestRegistrationService {

    private static final String OPEN = "OPEN";
    private static final String OUTPUT_REGISTERED = "OUTPUT_REGISTERED";
    private static final String SHA_256_PATTERN = "[0-9a-fA-F]{64}";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final TaskControlAcceptedExecutionResultClient taskControlClient;
    private final OutputManifestResolver manifestResolver;
    private final OutputManifestParser manifestParser;

    /**
     * <pre>
     * 构造 Manifest 登记服务
     * 用途：注入 Publication Control 本地事务资源、Task Control 只读客户端、受控 Resolver 和 V1 Parser。
     * </pre>
     */
    public ManifestRegistrationService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            TaskControlAcceptedExecutionResultClient taskControlClient,
            OutputManifestResolver manifestResolver,
            OutputManifestParser manifestParser
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.taskControlClient = taskControlClient;
        this.manifestResolver = manifestResolver;
        this.manifestParser = manifestParser;
    }

    /**
     * <pre>
     * 注册或幂等返回 Output Manifest
     * 用途：先完成所有远程预检，再以固定执行身份解析正文，最后提交本地原子登记事务。
     * 1. 读取 Intent 快照并确认请求引用等于 Worker Accepted Result 固定引用。
     * 2. 在事务外重新查询 Task Control Accepted Result，核验 SUCCEEDED、执行身份、输出引用和执行摘要。
     * 3. Resolver 返回原始正文及可选存储对象版本；摘要不匹配时不进入数据库事务。
     * 4. Parser 使用 Intent 固定身份校验正文，物理定位必须属于当前 Attempt。
     * 5. 本地事务锁定 Intent 并复核快照；并发重复请求由行锁串行化。
     * </pre>
     */
    public ManifestRegistrationResult register(RegisterManifestCommand command) {
        validate(command);

        IntentSnapshot intent = findIntent(command.writeIntentId())
                .orElseThrow(() -> new WriteIntentNotFoundException(command.writeIntentId()));

        if (!OPEN.equals(intent.status()) && !OUTPUT_REGISTERED.equals(intent.status())) {
            throw new WriteIntentStateConflictException(command.writeIntentId(), intent.status());
        }
        if (!intent.workerOutputManifestRef().equals(command.manifestRef())) {
            throw new ManifestReferenceMismatchException(command.writeIntentId());
        }

        AcceptedExecutionResult accepted;
        try {
            accepted = taskControlClient.findAccepted(
                    intent.taskId(), intent.attemptId(), intent.fencingToken(), intent.acceptedEventId()
            ).orElseThrow(() -> new AcceptedExecutionResultNotFoundException(intent.acceptedEventId()));
        } catch (RestClientException exception) {
            throw new TaskControlUnavailableException(exception);
        }
        validateAcceptedResult(intent, accepted);

        ResolvedOutputManifest resolved = manifestResolver.resolve(command.manifestRef());
        if (resolved.objectVersion() != null
                && (resolved.objectVersion().length() > 512
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(resolved.objectVersion()))) {
            throw new IllegalArgumentException("Manifest storage object version exceeds ASCII storage constraints");
        }
        byte[] rawContent = resolved.content();
        byte[] actualDigest = sha256(rawContent);
        byte[] expectedDigest = HexFormat.of().parseHex(command.manifestDigest());
        if (!MessageDigest.isEqual(actualDigest, expectedDigest)) {
            throw new ManifestDigestMismatchException(command.writeIntentId());
        }

        OutputManifest manifest = manifestParser.parse(
                rawContent,
                new OutputManifestParser.ExpectedIdentity(
                        intent.taskId(), intent.attemptId(), intent.fencingToken(), resolved.claimGeneration()
                )
        );
        if (!"2".equals(manifest.manifestVersion())) {
            throw new OutputManifestParser.OutputManifestParseException(
                    "New Manifest registrations must use manifestVersion 2 with explicit storage routing");
        }

        try {
            ManifestRegistrationResult result = transactionTemplate.execute(status ->
                    registerInTransaction(intent, command, manifest, actualDigest, resolved.objectVersion())
            );
            if (result == null) {
                throw new IllegalStateException("Manifest registration transaction produced no result");
            }
            return result;
        } catch (DuplicateKeyException exception) {
            // Manifest ID 全局唯一或 Intent 唯一约束冲突都不能覆盖既有登记。
            throw new ManifestImmutableConflictException(command.writeIntentId(), exception);
        }
    }

    /**
     * <pre>
     * 在本地事务中登记 Manifest 并推进 Intent
     * 用途：锁定 Intent 后复核预检快照，保证 Manifest 主记录、成员、审计和状态迁移原子提交。
     * 1. OUTPUT_REGISTERED 重试只在 Manifest 身份、引用、摘要、对象版本及成员数量一致时返回原记录。
     * 2. 首次登记只允许 OPEN；其他状态不得越过发布控制状态机。
     * 3. 更新状态必须匹配读取到的 state_revision，且影响行数必须恰为一行。
     * </pre>
     */
    private ManifestRegistrationResult registerInTransaction(
            IntentSnapshot preflightIntent,
            RegisterManifestCommand command,
            OutputManifest manifest,
            byte[] manifestDigest,
            String objectVersion
    ) {
        IntentSnapshot lockedIntent = lockIntent(command.writeIntentId());
        if (!preflightIntent.sameBinding(lockedIntent)) {
            throw new WriteIntentChangedException(command.writeIntentId());
        }

        if (OUTPUT_REGISTERED.equals(lockedIntent.status())) {
            return returnIfSameManifest(
                    lockedIntent, command, manifest, manifestDigest, objectVersion
            );
        }
        if (!OPEN.equals(lockedIntent.status())) {
            throw new WriteIntentStateConflictException(command.writeIntentId(), lockedIntent.status());
        }
        if (preflightIntent.stateRevision() != lockedIntent.stateRevision()) {
            throw new WriteIntentChangedException(command.writeIntentId());
        }

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, storage_object_version, manifest_digest,
                    manifest_schema_version, claim_generation, member_count, registered_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """,
                manifest.manifestId(),
                lockedIntent.writeIntentId(),
                command.manifestRef(),
                objectVersion,
                manifestDigest,
                manifest.manifestVersion(),
                manifest.claimGeneration(),
                manifest.members().size()
        );

        for (OutputManifest.Member member : manifest.members()) {
            jdbcTemplate.update("""
                    INSERT INTO dataset_manifest_object (
                        manifest_object_id, manifest_id, object_key, logical_object_id,
                        object_kind, physical_locator, physical_object_version,
                        schema_digest, content_digest, row_count, byte_size,
                        storage_engine, storage_profile_id, registered_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """,
                    newId(),
                    manifest.manifestId(),
                    member.objectKey(),
                    member.logicalObjectId(),
                    member.objectKind().name(),
                    member.physicalLocator(),
                    member.physicalObjectVersion(),
                    HexFormat.of().parseHex(member.schemaDigest()),
                    member.contentDigest() == null ? null : HexFormat.of().parseHex(member.contentDigest()),
                    member.rowCount(),
                    member.byteSize(),
                    member.storageEngine(),
                    member.storageProfileId()
            );
        }

        int updated = jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET status = ?, state_revision = state_revision + 1, updated_at = UTC_TIMESTAMP(6)
                WHERE write_intent_id = ? AND status = ? AND state_revision = ?
                """,
                OUTPUT_REGISTERED,
                lockedIntent.writeIntentId(),
                OPEN,
                lockedIntent.stateRevision()
        );
        if (updated != 1) {
            throw new WriteIntentChangedException(command.writeIntentId());
        }

        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id, correlation_id,
                    command_id, occurred_at
                ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, 'OUTPUT_MANIFEST_REGISTERED',
                          ?, ?, ?, UTC_TIMESTAMP(6))
                """,
                newId(),
                lockedIntent.writeIntentId(),
                lockedIntent.stateRevision() + 1,
                OPEN,
                OUTPUT_REGISTERED,
                command.actorId(),
                lockedIntent.taskId(),
                manifest.manifestId()
        );

        Timestamp timestamp = jdbcTemplate.queryForObject(
                "SELECT registered_at FROM dataset_output_manifest WHERE manifest_id = ?",
                Timestamp.class,
                manifest.manifestId()
        );
        if (timestamp == null) {
            throw new IllegalStateException("Registered Manifest has no registered_at timestamp");
        }

        return new ManifestRegistrationResult(
                lockedIntent.writeIntentId(),
                manifest.manifestId(),
                command.manifestRef(),
                HexFormat.of().formatHex(manifestDigest),
                manifest.manifestVersion(),
                manifest.members().size(),
                OUTPUT_REGISTERED,
                timestamp.toLocalDateTime(),
                objectVersion
        );
    }

    /**
     * <pre>
     * 判断已登记 Manifest 是否为相同内容重试
     * 用途：禁止同一 Intent 的 Manifest 被替换，仅在已持久化身份和摘要完全一致时返回原记录。
     * </pre>
     */
    private ManifestRegistrationResult returnIfSameManifest(
            IntentSnapshot intent,
            RegisterManifestCommand command,
            OutputManifest manifest,
            byte[] manifestDigest,
            String objectVersion
    ) {
        List<StoredManifest> rows = jdbcTemplate.query("""
                SELECT manifest_id, manifest_ref, storage_object_version, manifest_digest,
                       manifest_schema_version, claim_generation, member_count, registered_at
                FROM dataset_output_manifest
                WHERE write_intent_id = ?
                """,
                (rs, rowNum) -> new StoredManifest(
                        rs.getString("manifest_id"),
                        rs.getString("manifest_ref"),
                        rs.getString("storage_object_version"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("manifest_schema_version"),
                        rs.getObject("claim_generation") == null ? null : rs.getLong("claim_generation"),
                        rs.getInt("member_count"),
                        rs.getTimestamp("registered_at").toLocalDateTime()
                ),
                intent.writeIntentId()
        );
        if (rows.size() != 1) {
            throw new ManifestImmutableConflictException(intent.writeIntentId());
        }
        StoredManifest stored = rows.getFirst();
        boolean same = stored.manifestId().equals(manifest.manifestId())
                && stored.manifestRef().equals(command.manifestRef())
                && Objects.equals(stored.storageObjectVersion(), objectVersion)
                && MessageDigest.isEqual(stored.manifestDigest(), manifestDigest)
                && stored.schemaVersion().equals(manifest.manifestVersion())
                && Objects.equals(stored.claimGeneration(), manifest.claimGeneration())
                && stored.memberCount() == manifest.members().size();
        if (!same) {
            throw new ManifestImmutableConflictException(intent.writeIntentId());
        }

        return new ManifestRegistrationResult(
                intent.writeIntentId(),
                stored.manifestId(),
                stored.manifestRef(),
                HexFormat.of().formatHex(stored.manifestDigest()),
                stored.schemaVersion(),
                stored.memberCount(),
                OUTPUT_REGISTERED,
                stored.registeredAt(),
                stored.storageObjectVersion()
        );
    }

    /**
     * <pre>
     * 查询 Write Intent 登记前快照
     * 用途：在远程 Task Control 和 Resolver 调用之前读取固定执行身份及 Worker 输出凭证。
     * </pre>
     */
    private Optional<IntentSnapshot> findIntent(String writeIntentId) {
        return jdbcTemplate.query("""
                        SELECT write_intent_id, task_id, attempt_id, fencing_token,
                               accepted_event_id, worker_output_manifest_ref, worker_result_digest,
                               status, state_revision
                        FROM dataset_write_intent
                        WHERE write_intent_id = ?
                        """,
                (rs, rowNum) -> mapIntent(rs.getString("write_intent_id"),
                        rs.getString("task_id"),
                        rs.getString("attempt_id"),
                        rs.getLong("fencing_token"),
                        rs.getString("accepted_event_id"),
                        rs.getString("worker_output_manifest_ref"),
                        rs.getBytes("worker_result_digest"),
                        rs.getString("status"),
                        rs.getLong("state_revision")),
                writeIntentId
        ).stream().findFirst();
    }

    /**
     * <pre>
     * 在登记事务中锁定 Write Intent
     * 用途：串行化同一 Intent 的并发 Manifest 登记和其他状态迁移。
     * </pre>
     */
    private IntentSnapshot lockIntent(String writeIntentId) {
        return jdbcTemplate.query("""
                        SELECT write_intent_id, task_id, attempt_id, fencing_token,
                               accepted_event_id, worker_output_manifest_ref, worker_result_digest,
                               status, state_revision
                        FROM dataset_write_intent
                        WHERE write_intent_id = ?
                        FOR UPDATE
                        """,
                (rs, rowNum) -> mapIntent(rs.getString("write_intent_id"),
                        rs.getString("task_id"),
                        rs.getString("attempt_id"),
                        rs.getLong("fencing_token"),
                        rs.getString("accepted_event_id"),
                        rs.getString("worker_output_manifest_ref"),
                        rs.getBytes("worker_result_digest"),
                        rs.getString("status"),
                        rs.getLong("state_revision")),
                writeIntentId
        ).stream().findFirst().orElseThrow(() -> new WriteIntentNotFoundException(writeIntentId));
    }

    private IntentSnapshot mapIntent(
            String writeIntentId,
            String taskId,
            String attemptId,
            long fencingToken,
            String acceptedEventId,
            String workerOutputManifestRef,
            byte[] workerResultDigest,
            String status,
            long stateRevision
    ) {
        return new IntentSnapshot(writeIntentId, taskId, attemptId, fencingToken, acceptedEventId,
                workerOutputManifestRef, workerResultDigest, status, stateRevision);
    }

    /**
     * <pre>
     * 校验 Task Control Accepted Result
     * 用途：确认 Intent 固定的执行身份仍对应 Task Control 接受的成功结果和 Worker 输出凭证。
     * </pre>
     */
    private void validateAcceptedResult(IntentSnapshot intent, AcceptedExecutionResult accepted) {
        if (!intent.taskId().equals(accepted.taskId())
                || !intent.attemptId().equals(accepted.attemptId())
                || intent.fencingToken() != accepted.fencingToken()
                || !intent.acceptedEventId().equals(accepted.eventId())) {
            throw new AcceptedExecutionResultMismatchException(intent.writeIntentId());
        }
        if (!"SUCCEEDED".equals(accepted.outcome())) {
            throw new ExecutionResultNotSucceededException(accepted.outcome());
        }
        if (!intent.workerOutputManifestRef().equals(accepted.outputManifestRef())) {
            throw new AcceptedExecutionResultMismatchException(intent.writeIntentId());
        }
        if (accepted.resultDigest() == null || !accepted.resultDigest().matches(SHA_256_PATTERN)
                || intent.workerResultDigest() == null
                || !MessageDigest.isEqual(
                        intent.workerResultDigest(), HexFormat.of().parseHex(accepted.resultDigest())
                )) {
            throw new AcceptedExecutionResultMismatchException(intent.writeIntentId());
        }
    }

    /**
     * <pre>
     * 校验登记请求
     * 用途：在任何远程调用前检查引用、摘要和审计操作者字段的基本约束。
     * </pre>
     */
    private void validate(RegisterManifestCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.writeIntentId(), "writeIntentId");
        requireText(command.manifestRef(), "manifestRef");
        requireText(command.actorId(), "actorId");
        if (command.writeIntentId().length() > 64
                || command.manifestRef().length() > 512
                || command.actorId().length() > 64
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(command.writeIntentId())
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(command.manifestRef())
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(command.actorId())) {
            throw new IllegalArgumentException("Manifest registration request fields must fit ASCII storage constraints");
        }
        if (command.manifestDigest() == null || !command.manifestDigest().matches(SHA_256_PATTERN)) {
            throw new IllegalArgumentException("manifestDigest must be a 64-character SHA-256 hex value");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public record RegisterManifestCommand(
            String writeIntentId,
            String manifestRef,
            String manifestDigest,
            String actorId
    ) {
    }

    public record ManifestRegistrationResult(
            String writeIntentId,
            String manifestId,
            String manifestRef,
            String manifestDigest,
            String manifestSchemaVersion,
            int memberCount,
            String status,
            LocalDateTime registeredAt,
            String storageObjectVersion
    ) {
    }

    private record IntentSnapshot(
            String writeIntentId,
            String taskId,
            String attemptId,
            long fencingToken,
            String acceptedEventId,
            String workerOutputManifestRef,
            byte[] workerResultDigest,
            String status,
            long stateRevision
    ) {
        private IntentSnapshot {
            workerResultDigest = workerResultDigest == null ? null : workerResultDigest.clone();
        }

        @Override
        public byte[] workerResultDigest() {
            return workerResultDigest == null ? null : workerResultDigest.clone();
        }

        boolean sameBinding(IntentSnapshot other) {
            return writeIntentId.equals(other.writeIntentId)
                    && taskId.equals(other.taskId)
                    && attemptId.equals(other.attemptId)
                    && fencingToken == other.fencingToken
                    && acceptedEventId.equals(other.acceptedEventId)
                    && workerOutputManifestRef.equals(other.workerOutputManifestRef)
                    && Arrays.equals(workerResultDigest, other.workerResultDigest);
        }
    }

    private record StoredManifest(
            String manifestId,
            String manifestRef,
            String storageObjectVersion,
            byte[] manifestDigest,
            String schemaVersion,
            Long claimGeneration,
            int memberCount,
            LocalDateTime registeredAt
    ) {
    }

    public static class WriteIntentNotFoundException extends RuntimeException {
        public WriteIntentNotFoundException(String id) { super("Write Intent not found: " + id); }
    }

    public static class ManifestReferenceMismatchException extends RuntimeException {
        public ManifestReferenceMismatchException(String id) {
            super("Manifest reference does not match the Worker output reference fixed by Write Intent: " + id);
        }
    }

    public static class AcceptedExecutionResultNotFoundException extends RuntimeException {
        public AcceptedExecutionResultNotFoundException(String eventId) {
            super("Accepted Execution Result not found: " + eventId);
        }
    }

    public static class AcceptedExecutionResultMismatchException extends RuntimeException {
        public AcceptedExecutionResultMismatchException(String id) {
            super("Task Control Accepted Result does not match the Write Intent snapshot: " + id);
        }
    }

    public static class ExecutionResultNotSucceededException extends RuntimeException {
        public ExecutionResultNotSucceededException(String outcome) {
            super("Only SUCCEEDED execution results can register a Manifest; outcome=" + outcome);
        }
    }

    public static class TaskControlUnavailableException extends RuntimeException {
        public TaskControlUnavailableException(Throwable cause) {
            super("Task Control is unavailable; Manifest registration failed closed", cause);
        }
    }

    public static class ManifestDigestMismatchException extends RuntimeException {
        public ManifestDigestMismatchException(String id) {
            super("Manifest SHA-256 digest does not match the raw body for Write Intent: " + id);
        }
    }

    public static class ManifestImmutableConflictException extends RuntimeException {
        public ManifestImmutableConflictException(String id) {
            super("A different immutable Manifest is already registered for Write Intent: " + id);
        }
        public ManifestImmutableConflictException(String id, Throwable cause) {
            super("A different immutable Manifest is already registered for Write Intent: " + id, cause);
        }
    }

    public static class WriteIntentChangedException extends RuntimeException {
        public WriteIntentChangedException(String id) {
            super("Write Intent binding or state changed during Manifest preflight: " + id);
        }
    }

    public static class WriteIntentStateConflictException extends RuntimeException {
        public WriteIntentStateConflictException(String id, String status) {
            super("Write Intent is not eligible for Manifest registration: " + id + ", status=" + status);
        }
    }
}
