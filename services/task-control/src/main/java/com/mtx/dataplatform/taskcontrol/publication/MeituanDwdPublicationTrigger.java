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
 * 扫描 441 自动创建且已成功的美团 DWD Task，请求 Platform Management 补齐 WriteIntent 与 Publication。
 * 不重新执行 Worker，不重复写 Doris。来源以 Inbox.task_id 为准，完成态写回 Inbox，不跨库 JOIN。
 */
@Component
public class MeituanDwdPublicationTrigger {

    static final String DWD_PUBLICATION_OPEN = "OPEN";
    static final String DWD_PUBLICATION_COMPLETED = "COMPLETED";
    static final int MAX_BATCH_SIZE = 5;

    private static final Logger log = LoggerFactory.getLogger(MeituanDwdPublicationTrigger.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final MeituanDwdPublicationClient client;
    private final boolean enabled;
    private final Duration retryDelay;

    public MeituanDwdPublicationTrigger(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            MeituanDwdPublicationClient client,
            @Value("${task-control.meituan-order-dwd.publication-trigger.enabled:true}") boolean enabled,
            @Value("${task-control.meituan-order-dwd.publication-trigger.retry-delay:10s}") Duration retryDelay) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.client = client;
        this.enabled = enabled;
        this.retryDelay = retryDelay;
    }

    @Scheduled(fixedDelayString = "${task-control.meituan-order-dwd.publication-trigger.poll-delay:2000}")
    public void publishSucceeded() {
        if (!enabled) {
            return;
        }
        for (Candidate candidate : loadCandidates()) {
            try {
                client.publish(candidate);
            } catch (RuntimeException exception) {
                log.error("MEITUAN_DWD_PUBLICATION_TRIGGER_FAILED taskId={}", candidate.taskId(), exception);
                markRetrySafely(candidate.taskId());
                continue;
            }
            try {
                markCompleted(candidate.taskId());
            } catch (RuntimeException exception) {
                log.error("MEITUAN_DWD_PUBLICATION_COMPLETE_FAILED taskId={}", candidate.taskId(), exception);
                markRetrySafely(candidate.taskId());
            }
        }
    }

    List<Candidate> loadCandidates() {
        List<RawCandidate> rows = jdbc.query("""
                SELECT i.task_id, r.attempt_id, r.fencing_token, r.event_id,
                       s.pipeline_id, s.pipeline_version, s.input_refs_json
                FROM task_publication_committed_inbox inbox
                INNER JOIN task_instance i ON i.task_id = inbox.task_id
                INNER JOIN task_accepted_execution_result r ON r.task_id = i.task_id
                INNER JOIN task_execution_context_snapshot s ON s.task_id = i.task_id
                WHERE inbox.disposition = 'TASK_CREATED'
                  AND inbox.task_id IS NOT NULL
                  AND inbox.dwd_publication_status = ?
                  AND i.task_type = ?
                  AND r.outcome = 'SUCCEEDED'
                  AND (inbox.dwd_publication_next_attempt_at IS NULL
                       OR inbox.dwd_publication_next_attempt_at <= UTC_TIMESTAMP(6))
                ORDER BY inbox.dwd_publication_attempts ASC, i.created_at ASC
                LIMIT ?
                """, (rs, rowNum) -> new RawCandidate(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getString("event_id"),
                rs.getString("pipeline_id"),
                rs.getString("pipeline_version"),
                rs.getString("input_refs_json")),
                DWD_PUBLICATION_OPEN,
                PublicationCommittedService.DWD_TASK_TYPE,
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
                log.error("MEITUAN_DWD_PUBLICATION_CANDIDATE_INVALID taskId={}", row.taskId(), exception);
                markRetrySafely(row.taskId());
            }
        }
        return candidates;
    }

    void markCompleted(String taskId) {
        jdbc.update("""
                UPDATE task_publication_committed_inbox
                SET dwd_publication_status = ?
                WHERE task_id = ? AND dwd_publication_status = ?
                """, DWD_PUBLICATION_COMPLETED, taskId, DWD_PUBLICATION_OPEN);
    }

    void markRetry(String taskId) {
        jdbc.update("""
                UPDATE task_publication_committed_inbox
                SET dwd_publication_attempts = dwd_publication_attempts + 1,
                    dwd_publication_next_attempt_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND)
                WHERE task_id = ? AND dwd_publication_status = ?
                """, retryDelay.toNanos() / 1_000L, taskId, DWD_PUBLICATION_OPEN);
    }

    private void markRetrySafely(String taskId) {
        try {
            markRetry(taskId);
        } catch (RuntimeException exception) {
            log.error("MEITUAN_DWD_PUBLICATION_RETRY_MARK_FAILED taskId={}", taskId, exception);
        }
    }

    private InputRef firstInput(String json) {
        try {
            JsonNode array = objectMapper.readTree(json);
            if (array == null || !array.isArray() || array.isEmpty()) {
                throw new IllegalStateException("MEITUAN_DWD_INPUT_REFS_MISSING");
            }
            JsonNode first = array.get(0);
            String ref = first.path("ref").asText();
            String version = first.path("version").asText();
            if (ref == null || ref.isBlank() || version == null || version.isBlank()) {
                throw new IllegalStateException("MEITUAN_DWD_INPUT_REFS_INVALID");
            }
            return new InputRef(ref, version);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("MEITUAN_DWD_INPUT_REFS_CORRUPT", exception);
        }
    }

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
