package com.mtx.dataplatform.taskcontrol.publication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 扫描 441 自动创建且已成功的美团 ODS Task，请求 Platform Management 完成 ODS 发布。
 *
 * <p><b>为什么由 Task Control 触发</b>：ODS Task 的成功事实（Task、Attempt、Accepted Result）由 Task Control 权威持有，
 * Platform Management 不应反向读取 Task Control 数据库。因此沿用 08df68c 已建立的 DWD 触发模式：
 * Task Control 扫描自己的库，再通过内部 HTTP 请求 Platform Management 复用既有
 * WriteIntent → Manifest → Validation → Prepare → Publish 编排。</p>
 *
 * <p><b>为什么不重新执行 Worker</b>：本类只补「发布意图与发布动作」，Worker 已写出的 Doris 行与 Manifest 不再重算，
 * 避免重复写 ODS。</p>
 *
 * <p><b>幂等与并发</b>：候选身份是 {@code task_ingestion_event_inbox} 的一行（event_id 主键），进度列
 * {@code ods_publication_status} 用 {@code WHERE status = 'OPEN'} 的条件更新收敛；
 * Platform Management 侧另有 callerScope + idempotencyKey 与 Pointer CAS 兜底，
 * 因此重复扫描、进程重启或多实例并发都不会产生第二条 Publication。</p>
 */
@Component
public class MeituanOdsPublicationTrigger {

    /** 待自动发布。 */
    static final String ODS_PUBLICATION_OPEN = "OPEN";
    /** 已确认发布完成（含幂等命中已发布意图）。 */
    static final String ODS_PUBLICATION_COMPLETED = "COMPLETED";
    /** 只处理美团 441 订单观察任务；其它 ODS 任务类型不在此自动发布。 */
    static final String ODS_TASK_TYPE = "MEITUAN_ORDER_OBSERVATION";
    static final int MAX_BATCH_SIZE = 5;

    private static final Logger log = LoggerFactory.getLogger(MeituanOdsPublicationTrigger.class);

    private final JdbcTemplate jdbc;
    private final MeituanOdsPublicationClient client;
    private final boolean enabled;
    private final Duration retryDelay;

    public MeituanOdsPublicationTrigger(
            JdbcTemplate jdbc,
            MeituanOdsPublicationClient client,
            @Value("${task-control.meituan-order-ods.publication-trigger.enabled:true}") boolean enabled,
            @Value("${task-control.meituan-order-ods.publication-trigger.retry-delay:10s}") Duration retryDelay) {
        this.jdbc = jdbc;
        this.client = client;
        this.enabled = enabled;
        this.retryDelay = retryDelay;
    }

    @Scheduled(fixedDelayString = "${task-control.meituan-order-ods.publication-trigger.poll-delay:2000}")
    public void publishSucceeded() {
        if (!enabled) {
            return;
        }
        for (Candidate candidate : loadCandidates()) {
            try {
                client.publish(candidate);
            } catch (RuntimeException exception) {
                // 发布失败必须保留 OPEN 并退避，不能把失败当成功写 COMPLETED。
                log.error("MEITUAN_ODS_PUBLICATION_TRIGGER_FAILED taskId={}", candidate.taskId(), exception);
                markRetrySafely(candidate.taskId());
                continue;
            }
            try {
                markCompleted(candidate.taskId());
            } catch (RuntimeException exception) {
                // 发布已成功但进度未写回：保留 OPEN，下一轮会幂等命中已发布意图。
                log.error("MEITUAN_ODS_PUBLICATION_COMPLETE_FAILED taskId={}", candidate.taskId(), exception);
                markRetrySafely(candidate.taskId());
            }
        }
    }

    List<Candidate> loadCandidates() {
        return jdbc.query("""
                SELECT i.task_id, r.attempt_id, r.fencing_token, r.event_id,
                       s.pipeline_id, s.pipeline_version,
                       inbox.raw_payload_ref, inbox.payload_sha256
                FROM task_ingestion_event_inbox inbox
                INNER JOIN task_instance i ON i.task_id = inbox.task_id
                INNER JOIN task_accepted_execution_result r ON r.task_id = i.task_id
                INNER JOIN task_execution_context_snapshot s ON s.task_id = i.task_id
                WHERE inbox.disposition = 'TASK_CREATED'
                  AND inbox.task_id IS NOT NULL
                  AND inbox.ods_publication_status = ?
                  AND i.task_type = ?
                  AND i.status = 'SUCCEEDED'
                  AND r.outcome = 'SUCCEEDED'
                  AND (inbox.ods_publication_next_attempt_at IS NULL
                       OR inbox.ods_publication_next_attempt_at <= UTC_TIMESTAMP(6))
                ORDER BY inbox.ods_publication_attempts ASC, i.created_at ASC
                LIMIT ?
                """, (rs, rowNum) -> new Candidate(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getString("event_id"),
                rs.getString("pipeline_id"),
                rs.getString("pipeline_version"),
                rs.getString("raw_payload_ref"),
                rs.getString("payload_sha256")),
                ODS_PUBLICATION_OPEN,
                ODS_TASK_TYPE,
                MAX_BATCH_SIZE);
    }

    void markCompleted(String taskId) {
        jdbc.update("""
                UPDATE task_ingestion_event_inbox
                SET ods_publication_status = ?
                WHERE task_id = ? AND ods_publication_status = ?
                """, ODS_PUBLICATION_COMPLETED, taskId, ODS_PUBLICATION_OPEN);
    }

    void markRetry(String taskId) {
        jdbc.update("""
                UPDATE task_ingestion_event_inbox
                SET ods_publication_attempts = ods_publication_attempts + 1,
                    ods_publication_next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND)
                WHERE task_id = ? AND ods_publication_status = ?
                """, retryDelay.toNanos() / 1_000L, taskId, ODS_PUBLICATION_OPEN);
    }

    private void markRetrySafely(String taskId) {
        try {
            markRetry(taskId);
        } catch (RuntimeException exception) {
            log.error("MEITUAN_ODS_PUBLICATION_RETRY_MARK_FAILED taskId={}", taskId, exception);
        }
    }

    /**
     * 一条待自动发布的 ODS Task。
     *
     * <p>{@code inputManifestRef}/{@code inputManifestDigest} 直接取自 Ingestion Inbox 的
     * {@code raw_payload_ref}/{@code payload_sha256}：这两个值就是创建该 Task 时使用的输入引用与摘要，
     * 不需要再从 JSON 里解析，也不会与 Task 实际输入漂移。</p>
     */
    public record Candidate(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String pipelineId,
            String pipelineVersion,
            String inputManifestRef,
            String inputManifestDigest) {
    }
}
