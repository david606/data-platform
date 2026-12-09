package com.mtx.dataplatform.taskcontrol.execution;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * <pre>
 * 主题：已接受执行结果查询
 * 用途：为内部调用方提供 Task Control 已正式接受的执行结果事实。
 * 1. 仅查询 accepted result，不读取 Kafka、Inbox 或 Worker Runtime 数据库。
 * 2. 同时核对 Task、Attempt、Fencing Token、Event ID 和终态，避免凭单个标识认定结果有效。
 * 3. 查询接口只读；未找到完全匹配的已接受结果时返回空值，由调用方按失败关闭处理。
 * </pre>
 */
@Service
public class TaskAcceptedExecutionResultQueryService {

    private final JdbcTemplate jdbcTemplate;

    public TaskAcceptedExecutionResultQueryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * <pre>
     * 主题：按完整执行身份查询已接受结果
     * 1. Task、Attempt、Fencing Token 和 Event ID 必须全部匹配。
     * 2. Task 与 Attempt 的状态必须和已接受结果 outcome 一致。
     * 3. FAILED 结果也作为真实接受事实返回；是否允许进入发布流程由 Publication Control 决定。
     * </pre>
     */
    public Optional<AcceptedExecutionResult> findAccepted(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId
    ) {
        if (taskId == null || taskId.isBlank()
                || attemptId == null || attemptId.isBlank()
                || eventId == null || eventId.isBlank()
                || fencingToken < 1) {
            return Optional.empty();
        }

        List<AcceptedExecutionResult> rows = jdbcTemplate.query("""
                SELECT accepted.task_id, accepted.attempt_id, accepted.fencing_token,
                       accepted.event_id, accepted.outcome, accepted.output_manifest_ref,
                       accepted.result_digest, accepted.failure_category,
                       accepted.safe_error_code, accepted.accepted_at
                FROM task_accepted_execution_result accepted
                INNER JOIN task_instance task
                    ON task.task_id = accepted.task_id
                   AND task.status = accepted.outcome
                INNER JOIN task_attempt attempt
                    ON attempt.task_id = accepted.task_id
                   AND attempt.attempt_id = accepted.attempt_id
                   AND attempt.fencing_token = accepted.fencing_token
                   AND attempt.status = accepted.outcome
                WHERE accepted.task_id = ?
                  AND accepted.attempt_id = ?
                  AND accepted.fencing_token = ?
                  AND accepted.event_id = ?
                """,
                (rs, rowNum) -> new AcceptedExecutionResult(
                        rs.getString("task_id"),
                        rs.getString("attempt_id"),
                        rs.getLong("fencing_token"),
                        rs.getString("event_id"),
                        rs.getString("outcome"),
                        rs.getString("output_manifest_ref"),
                        rs.getString("result_digest"),
                        rs.getString("failure_category"),
                        rs.getString("safe_error_code"),
                        rs.getTimestamp("accepted_at").toLocalDateTime()
                ),
                taskId, attemptId, fencingToken, eventId
        );

        return rows.stream().findFirst();
    }

    /**
     * <pre>
     * 主题：已接受执行结果查询响应
     * 1. 字段直接来自 Task Control 的 accepted-result 权威记录。
     * 2. acceptedAt 用于审计和排查，不作为跨服务排序或一致性依据。
     * </pre>
     */
    public record AcceptedExecutionResult(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String outcome,
            String outputManifestRef,
            String resultDigest,
            String failureCategory,
            String safeErrorCode,
            LocalDateTime acceptedAt
    ) {
    }
}
