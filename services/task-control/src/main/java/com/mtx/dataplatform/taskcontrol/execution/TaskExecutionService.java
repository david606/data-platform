package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * <pre>
 * Task Execution 领域状态服务
 * 用途：维护 Task、Attempt、Fencing Token 和 Accepted Execution Result 的权威状态。
 * 1. Task Control 独占任务执行状态和 Accepted Result 的写入权。
 * 2. 每次分配新 Attempt 都递增 Fencing Token，使旧 Attempt 的迟到结果失效。
 * 3. 只处理业务判定，不依赖 Kafka 传输细节，也不负责 Dataset Publication。
 * 4. 状态更新、Accepted Result 和处理报告在本地事务中保持一致。
 * </pre>
 */
@Service
public class TaskExecutionService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /**
     * <pre>
     * 构造 Task Execution 状态服务
     * 用途：注入 Task Control 数据库访问和本地事务模板，维护任务执行权威状态。
     * </pre>
     */
    public TaskExecutionService(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * <pre>
     * 创建 Task 并分配首个 Attempt。
     * 用途：在同一事务中创建 Task 和首个 RUNNING Attempt，并将初始 Fencing Token 设为 1。
     * Task 与首个 Attempt 在同一事务中创建，初始 Fencing Token 从 1 开始。
     * </pre>
     */
    public TaskAssignment createTask(String taskType) {
        requireText(taskType, "taskType");
        return transactionTemplate.execute(status -> {
            String taskId = id();
            String attemptId = id();
            jdbcTemplate.update("""
                    INSERT INTO task_instance (
                        task_id, task_type, status, current_attempt_id,
                        current_fencing_token, created_at, updated_at
                    ) VALUES (?, ?, 'RUNNING', ?, 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """, taskId, taskType, attemptId);
            jdbcTemplate.update("""
                    INSERT INTO task_attempt (
                        attempt_id, task_id, fencing_token, status, created_at
                    ) VALUES (?, ?, 1, 'RUNNING', UTC_TIMESTAMP(6))
                    """, attemptId, taskId);
            return new TaskAssignment(taskId, attemptId, 1L, "RUNNING");
        });
    }

    /**
     * <pre>
     * 分配下一次 Attempt
     * 用途：使当前 Attempt 失效并分配递增的 Fencing Token。
     * 1. Task 行锁将 Attempt 重新分配与结果接受串行化。
     * 2. 旧 Attempt 的迟到结果不能覆盖新 Attempt 的执行状态。
     * </pre>
     */
    public TaskAssignment allocateNextAttempt(String taskId) {
        requireText(taskId, "taskId");
        return transactionTemplate.execute(status -> {
            TaskRow task = lockTask(taskId);
            if (!"RUNNING".equals(task.status())) {
                throw new IllegalStateException("Task is not eligible for another attempt");
            }
            long nextToken = Math.addExact(task.fencingToken(), 1L);
            String nextAttemptId = id();
            jdbcTemplate.update("""
                    UPDATE task_attempt
                    SET status = 'SUPERSEDED'
                    WHERE task_id = ? AND attempt_id = ? AND status = 'RUNNING'
                    """, taskId, task.attemptId());
            jdbcTemplate.update("""
                    INSERT INTO task_attempt (
                        attempt_id, task_id, fencing_token, status, created_at
                    ) VALUES (?, ?, ?, 'RUNNING', UTC_TIMESTAMP(6))
                    """, nextAttemptId, taskId, nextToken);
            jdbcTemplate.update("""
                    UPDATE task_instance
                    SET current_attempt_id = ?, current_fencing_token = ?, updated_at = UTC_TIMESTAMP(6)
                    WHERE task_id = ?
                    """, nextAttemptId, nextToken, taskId);
            return new TaskAssignment(taskId, nextAttemptId, nextToken, "RUNNING");
        });
    }

    /**
     * <pre>
     * 接受一条执行结果事实
     * 用途：按 Kafka Event ID 幂等键和当前 Attempt 身份判定是否接受结果。
     * 1. Task 行锁使结果判定与 Attempt 重新分配互斥。
     * 2. 只有当前 Fencing Token 对应的 Attempt 可以推进 Task 终态。
     * </pre>
     */
    public ResultDecision acceptResult(
            String eventId,
            String eventType,
            TaskExecutionResultPayload payload
    ) {
        requireText(eventId, "eventId");
        requireText(eventType, "eventType");
        if (payload == null) {
            throw new IllegalArgumentException("payload is required");
        }
        requireText(payload.taskId(), "taskId");
        requireText(payload.attemptId(), "attemptId");
        if (payload.fencingToken() < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }

        String outcome = switch (eventType) {
            case "task.execution.succeeded" -> "SUCCEEDED";
            case "task.execution.failed" -> "FAILED";
            default -> throw new IllegalArgumentException("Unsupported execution result event type");
        };
        if ("SUCCEEDED".equals(outcome)) {
            requireText(payload.outputManifestRef(), "outputManifestRef");
            requireText(payload.resultDigest(), "resultDigest");
            if (!payload.resultDigest().matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("resultDigest must be a SHA-256 hex digest");
            }
        } else {
            requireText(payload.failureCategory(), "failureCategory");
            requireText(payload.safeErrorCode(), "safeErrorCode");
        }

        return transactionTemplate.execute(status -> {
            Integer alreadySeen = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM task_execution_result_report WHERE event_id = ?",
                    Integer.class, eventId);
            if (alreadySeen != null && alreadySeen > 0) {
                return new ResultDecision("DUPLICATE", "EVENT_ALREADY_PROCESSED");
            }

            TaskRow task = lockTask(payload.taskId());
            String disposition;
            String reason = null;
            if (!task.attemptId().equals(payload.attemptId())
                    || task.fencingToken() != payload.fencingToken()) {
                disposition = "STALE_ATTEMPT";
                reason = "FENCING_TOKEN_MISMATCH";
            } else if (!"RUNNING".equals(task.status())) {
                AcceptedRow accepted = findAccepted(payload.taskId());
                if (accepted != null
                        && accepted.attemptId().equals(payload.attemptId())
                        && accepted.outcome().equals(outcome)
                        && java.util.Objects.equals(accepted.outputManifestRef(), payload.outputManifestRef())
                        && java.util.Objects.equals(accepted.resultDigest(), payload.resultDigest())
                        && java.util.Objects.equals(accepted.failureCategory(), payload.failureCategory())
                        && java.util.Objects.equals(accepted.safeErrorCode(), payload.safeErrorCode())) {
                    disposition = "DUPLICATE";
                    reason = "SAME_ATTEMPT_RESULT_ALREADY_ACCEPTED";
                } else if (accepted != null && accepted.attemptId().equals(payload.attemptId())) {
                    disposition = "CONFLICT";
                    reason = "ATTEMPT_RESULT_CONFLICT";
                } else {
                    disposition = "TASK_TERMINAL";
                    reason = "TASK_ALREADY_TERMINAL";
                }
            } else {
                jdbcTemplate.update("""
                        INSERT INTO task_accepted_execution_result (
                            task_id, attempt_id, fencing_token, event_id, outcome,
                            output_manifest_ref, result_digest, failure_category,
                            safe_error_code, accepted_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                        """,
                        payload.taskId(), payload.attemptId(), payload.fencingToken(), eventId, outcome,
                        payload.outputManifestRef(), payload.resultDigest(),
                        payload.failureCategory(), payload.safeErrorCode());
                jdbcTemplate.update("""
                        UPDATE task_instance
                        SET status = ?, updated_at = UTC_TIMESTAMP(6)
                        WHERE task_id = ?
                        """, outcome, payload.taskId());
                jdbcTemplate.update("""
                        UPDATE task_attempt
                        SET status = ?, completed_at = UTC_TIMESTAMP(6)
                        WHERE task_id = ? AND attempt_id = ?
                        """, outcome, payload.taskId(), payload.attemptId());
                disposition = "ACCEPTED";
            }

            jdbcTemplate.update("""
                    INSERT INTO task_execution_result_report (
                        event_id, task_id, attempt_id, fencing_token, reported_outcome,
                        disposition, reason_code, received_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """,
                    eventId, payload.taskId(), payload.attemptId(), payload.fencingToken(),
                    outcome, disposition, reason);
            return new ResultDecision(disposition, reason);
        });
    }

    /**
     * <pre>
     * 锁定并读取 Task 当前状态
     * 用途：串行化 Attempt 重新分配和执行结果接受操作。
     * </pre>
     */
    private TaskRow lockTask(String taskId) {
        return jdbcTemplate.query("""
                SELECT current_attempt_id, current_fencing_token, status
                FROM task_instance WHERE task_id = ? FOR UPDATE
                """, rs -> {
            if (!rs.next()) {
                throw new IllegalArgumentException("Task not found");
            }
            return new TaskRow(rs.getString("current_attempt_id"),
                    rs.getLong("current_fencing_token"), rs.getString("status"));
        }, taskId);
    }

    /**
     * <pre>
     * 查询 Task 已接受的终态结果
     * 用途：判定重复 Event ID 是否与已保存的执行结果完全一致。
     * </pre>
     */
    private AcceptedRow findAccepted(String taskId) {
        return jdbcTemplate.query("""
                SELECT attempt_id, outcome, output_manifest_ref, result_digest, failure_category, safe_error_code
                FROM task_accepted_execution_result WHERE task_id = ?
                """, rs -> rs.next()
                ? new AcceptedRow(rs.getString("attempt_id"), rs.getString("outcome"),
                        rs.getString("output_manifest_ref"), rs.getString("result_digest"),
                        rs.getString("failure_category"), rs.getString("safe_error_code"))
                : null, taskId);
    }

    /**
     * <pre>
     * 生成 Task Control 内部标识
     * 用途：为 Task 和 Attempt 创建无分隔符 UUID 标识，满足当前数据库字段约束。
     * </pre>
     */
    private static String id() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * <pre>
     * 校验任务必填文本
     * 用途：拒绝空白 Task 类型或身份字段，避免创建不完整的执行控制记录。
     * </pre>
     */
    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }

    /**
     * <pre>
     * Task 当前状态快照
     * 用途：保存锁定读取的当前 Attempt、Fencing Token 和 Task 状态。
     * </pre>
     */
    private record TaskRow(String attemptId, long fencingToken, String status) {
    }

    /**
     * <pre>
     * 已接受执行结果快照
     * 用途：用于判定同一 Task 的重复终态事件是否与原结果一致。
     * </pre>
     */
    private record AcceptedRow(
            String attemptId, String outcome, String outputManifestRef, String resultDigest,
            String failureCategory, String safeErrorCode
    ) {
    }

    /**
     * <pre>
     * Task Attempt 分配结果
     * 用途：返回 Task、Attempt、Fencing Token 和当前执行状态。
     * </pre>
     */
    public record TaskAssignment(String taskId, String attemptId, long fencingToken, String status) {
    }

    /**
     * <pre>
     * 执行结果处理判定
     * 用途：向 Inbox 层返回接受、重复、冲突或过期等处理结论。
     * </pre>
     */
    public record ResultDecision(String disposition, String reasonCode) {
    }
}
