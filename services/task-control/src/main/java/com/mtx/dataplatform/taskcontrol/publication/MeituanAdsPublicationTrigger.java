package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 扫描已成功的美团订单日订单量指标（ADS）Task，请求 Platform Management 完成 ADS 发布。
 *
 * <p><b>为什么由 Task Control 触发</b>：ADS Task 的成功事实（Task、Attempt、Accepted Result）
 * 由 Task Control 权威持有，Platform Management 不应反向读取 Task Control 数据库。
 * 因此沿用 {@link MeituanOdsPublicationTrigger} / {@link MeituanDwdPublicationTrigger} /
 * {@link MeituanDimPublicationTrigger} / {@link MeituanDwsPublicationTrigger} 已建立的同一模式：
 * Task Control 扫描自己的库，再通过内部 HTTP 请求 Platform Management 复用既有
 * WriteIntent → Manifest → Validation → Prepare → Publish 编排。</p>
 *
 * <p><b>为什么不重新执行 Worker</b>：本类只补「发布意图与发布动作」，
 * Worker 已写出的 {@code ads_meituan_order_daily_metric} 行与 Manifest 不再重算，
 * 避免重复写指标行，也不会重新读取已发布 DWS 输入。</p>
 *
 * <p><b>进度行从哪来</b>：ODS/DWD 的进度挂在各自的 Inbox 行上（因为那两层由平台自动建任务），
 * 而 ADS 任务当前仍由人工 {@code POST /internal/tasks} 创建
 * （<b>DWS Publication COMMITTED 不会自动创建 ADS Task —— 本次交付报告中明确标注为「未实现」</b>），
 * 没有对应 Inbox 行。因此本类在每轮扫描前先做一次「发现」：为已成功且结果已被接受的 ADS 任务补建进度行
 * （{@code ON DUPLICATE KEY UPDATE} 空操作，重复执行不改变既有进度）。
 * 进度表不承载 ODS/DWD/DIM/DWS 的业务语义，只表达 ADS 自己的 OPEN / COMPLETED。</p>
 *
 * <p><b>幂等与并发</b>：进度行唯一键是 {@code (dataset_id, task_id, attempt_id)}，
 * 即任务要求的三元幂等关系；进度推进用 {@code WHERE status = 'OPEN'} 的条件更新收敛。
 * Platform Management 侧另有 callerScope + idempotencyKey 与 Pointer CAS 兜底，
 * 因此重复扫描、任务重放或多实例并发都不会产生第二条 Publication。</p>
 *
 * <p><b>只处理 SUCCEEDED 且已被接受的 Task</b>：候选查询同时要求
 * {@code task_instance.status = 'SUCCEEDED'} 与
 * {@code task_accepted_execution_result.outcome = 'SUCCEEDED'}；
 * 只有后者存在才说明结果已被权威接受，未接受的执行结果不得进入发布。
 * ADS 的失败关闭（无已发布 DWS 输入、已发布 DWS 值不一致、摘要不符）会以 FAILED 结果被拒绝，
 * 因此这类任务永远不会成为候选，也就不会产生虚假的零值指标。</p>
 */
@Component
public class MeituanAdsPublicationTrigger {

    /** 待自动发布。 */
    static final String ADS_PUBLICATION_OPEN = "OPEN";
    /** 已确认发布完成（含幂等命中已发布意图）。 */
    static final String ADS_PUBLICATION_COMPLETED = "COMPLETED";
    /** 只处理美团订单日订单量指标任务；其它任务类型不在此自动发布。 */
    static final String ADS_TASK_TYPE = "MEITUAN_ORDER_ADS_DAILY_METRIC";
    /** ADS 发布目标数据集；与 {@code AdsMeituanOrderDailyMetricReadModel.DATASET_ID} 逐字相等。 */
    static final String ADS_DATASET_ID = "dataset.example.ads-meituan-order-daily-metric";
    static final int MAX_BATCH_SIZE = 5;

    private static final Logger log = LoggerFactory.getLogger(MeituanAdsPublicationTrigger.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final MeituanAdsPublicationClient client;
    private final boolean enabled;
    private final Duration retryDelay;

    public MeituanAdsPublicationTrigger(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            MeituanAdsPublicationClient client,
            @Value("${task-control.meituan-ads.publication-trigger.enabled:true}") boolean enabled,
            @Value("${task-control.meituan-ads.publication-trigger.retry-delay:10s}") Duration retryDelay) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.client = client;
        this.enabled = enabled;
        this.retryDelay = retryDelay;
    }

    @Scheduled(fixedDelayString = "${task-control.meituan-ads.publication-trigger.poll-delay:2000}")
    public void publishSucceeded() {
        if (!enabled) {
            return;
        }
        try {
            seedMissingProgress();
        } catch (RuntimeException exception) {
            // 发现阶段失败不影响已存在的进度行继续推进。
            log.error("MEITUAN_ADS_PUBLICATION_SEED_FAILED", exception);
        }
        for (Candidate candidate : loadCandidates()) {
            try {
                client.publish(candidate);
            } catch (RuntimeException exception) {
                // 发布失败必须保留 OPEN 并退避，不能把失败当成功写 COMPLETED。
                log.error("MEITUAN_ADS_PUBLICATION_TRIGGER_FAILED taskId={}", candidate.taskId(), exception);
                markRetrySafely(candidate.taskId(), candidate.attemptId());
                continue;
            }
            try {
                markCompleted(candidate.taskId(), candidate.attemptId());
            } catch (RuntimeException exception) {
                // 发布已成功但进度未写回：保留 OPEN，下一轮会幂等命中已发布意图。
                log.error("MEITUAN_ADS_PUBLICATION_COMPLETE_FAILED taskId={}", candidate.taskId(), exception);
                markRetrySafely(candidate.taskId(), candidate.attemptId());
            }
        }
    }

    /**
     * 为「已成功且结果已被接受」的 ADS 任务补建进度行。
     *
     * <p>幂等由唯一键 {@code (dataset_id, task_id, attempt_id)} 保证：
     * {@code ON DUPLICATE KEY UPDATE progress_id = progress_id} 是空操作，
     * 不会把已完成（COMPLETED）的行重置回 OPEN，也不会覆盖退避时间。</p>
     */
    int seedMissingProgress() {
        return jdbc.update("""
                INSERT INTO task_ads_publication_progress
                    (dataset_id, task_id, attempt_id, status, attempts, next_attempt_at, created_at, updated_at)
                SELECT ?, i.task_id, i.current_attempt_id, ?, 0, NULL, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                FROM task_instance i
                INNER JOIN task_accepted_execution_result r
                    ON r.task_id = i.task_id AND r.attempt_id = i.current_attempt_id
                WHERE i.task_type = ?
                  AND i.status = 'SUCCEEDED'
                  AND r.outcome = 'SUCCEEDED'
                ON DUPLICATE KEY UPDATE progress_id = progress_id
                """, ADS_DATASET_ID, ADS_PUBLICATION_OPEN, ADS_TASK_TYPE);
    }

    /**
     * 读取本轮候选：已成功、已被接受、仍为 OPEN 且已到重试时间的 ADS 任务。
     *
     * <p>进度行绑定的是「当时成功的 Attempt」。这里额外要求该 Attempt 仍是任务当前 Attempt，
     * 因此任务重放后旧 Attempt 的进度行不会把已被取代的执行结果送进发布。</p>
     */
    List<Candidate> loadCandidates() {
        List<RawCandidate> rows = jdbc.query("""
                SELECT progress.task_id, progress.attempt_id, r.fencing_token, r.event_id,
                       s.pipeline_id, s.pipeline_version, s.input_refs_json
                FROM task_ads_publication_progress progress
                INNER JOIN task_instance i
                    ON i.task_id = progress.task_id AND i.current_attempt_id = progress.attempt_id
                INNER JOIN task_accepted_execution_result r
                    ON r.task_id = i.task_id AND r.attempt_id = i.current_attempt_id
                INNER JOIN task_execution_context_snapshot s ON s.task_id = i.task_id
                WHERE progress.dataset_id = ?
                  AND progress.status = ?
                  AND i.task_type = ?
                  AND i.status = 'SUCCEEDED'
                  AND r.outcome = 'SUCCEEDED'
                  AND (progress.next_attempt_at IS NULL
                       OR progress.next_attempt_at <= UTC_TIMESTAMP(6))
                ORDER BY progress.attempts ASC, i.created_at ASC
                LIMIT ?
                """, (rs, rowNum) -> new RawCandidate(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getString("event_id"),
                rs.getString("pipeline_id"),
                rs.getString("pipeline_version"),
                rs.getString("input_refs_json")),
                ADS_DATASET_ID,
                ADS_PUBLICATION_OPEN,
                ADS_TASK_TYPE,
                MAX_BATCH_SIZE);

        List<Candidate> candidates = new ArrayList<>(rows.size());
        for (RawCandidate row : rows) {
            try {
                InputRef input = firstInput(row.inputRefsJson());
                candidates.add(new Candidate(
                        row.taskId(),
                        row.attemptId(),
                        row.fencingToken(),
                        row.eventId(),
                        row.pipelineId(),
                        row.pipelineVersion(),
                        input.ref(),
                        input.digest()));
            } catch (RuntimeException exception) {
                // 输入引用非法时不能把空值送进发布编排，记录并退避。
                log.error("MEITUAN_ADS_PUBLICATION_CANDIDATE_INVALID taskId={}", row.taskId(), exception);
                markRetrySafely(row.taskId(), row.attemptId());
            }
        }
        return candidates;
    }

    void markCompleted(String taskId, String attemptId) {
        jdbc.update("""
                UPDATE task_ads_publication_progress
                SET status = ?, updated_at = UTC_TIMESTAMP(6)
                WHERE task_id = ? AND attempt_id = ? AND status = ?
                """, ADS_PUBLICATION_COMPLETED, taskId, attemptId, ADS_PUBLICATION_OPEN);
    }

    void markRetry(String taskId, String attemptId) {
        jdbc.update("""
                UPDATE task_ads_publication_progress
                SET attempts = attempts + 1,
                    next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND),
                    updated_at = UTC_TIMESTAMP(6)
                WHERE task_id = ? AND attempt_id = ? AND status = ?
                """, retryDelay.toNanos() / 1_000L, taskId, attemptId, ADS_PUBLICATION_OPEN);
    }

    private void markRetrySafely(String taskId, String attemptId) {
        try {
            markRetry(taskId, attemptId);
        } catch (RuntimeException exception) {
            log.error("MEITUAN_ADS_PUBLICATION_RETRY_MARK_FAILED taskId={}", taskId, exception);
        }
    }

    /**
     * 从 {@code input_refs_json} 取第一个输入引用的 ref 与 version。
     *
     * <p>ADS Executor 只接受恰好一个输入（{@code dws-window://{statDate}}，与 DWS 同一种窗口描述），
     * 这里只读第一个元素；结构非法时失败关闭。{@code version} 是该窗口描述的内容摘要（SHA-256 hex），
     * 直接作为发布意图的 {@code inputManifestDigest}，与创建 Task 时的输入事实一致。</p>
     */
    private InputRef firstInput(String json) {
        try {
            JsonNode array = objectMapper.readTree(json);
            if (array == null || !array.isArray() || array.isEmpty()) {
                throw new IllegalStateException("MEITUAN_ADS_INPUT_REFS_MISSING");
            }
            JsonNode first = array.get(0);
            String ref = first.path("ref").asText();
            String version = first.path("version").asText();
            if (ref == null || ref.isBlank() || version == null || version.isBlank()) {
                throw new IllegalStateException("MEITUAN_ADS_INPUT_REFS_INVALID");
            }
            return new InputRef(ref, version);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("MEITUAN_ADS_INPUT_REFS_CORRUPT", exception);
        }
    }

    /**
     * 一条待自动发布的 ADS Task。
     *
     * <p>{@code inputManifestRef} 是任务执行上下文固定的输入引用（{@code dws-window://{statDate}}），
     * {@code inputManifestDigest} 是该引用的 version，即窗口描述的内容摘要。</p>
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

    private record RawCandidate(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String pipelineId,
            String pipelineVersion,
            String inputRefsJson) {
    }

    private record InputRef(String ref, String digest) {
    }
}
