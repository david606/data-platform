package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;

/**
 * 订单 DWS 的 Doris 物理写入端口。
 *
 * <p>与 {@link DorisDwdMeituanOrderWriter} / {@link DorisDimMeituanOrderStatusWriter} 结构对称：
 * 表名与列名在代码中固定，调用方不能传入 SQL 标识符。物理身份同样是 Claim 四元组。</p>
 *
 * <p><b>本表零可空列</b>，因此读写都用严格入口：全部 {@code getLong} / {@code getString}，
 * 不需要 {@code getObject(..., Long.class)}，也不存在「NULL 被读成 0」的风险。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwsMeituanOrderStatusDailyWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dws_meituan_order_status_daily (
                task_id, attempt_id, fencing_token, claim_generation,
                stat_date, aggregate_rule_version,
                dwd_row_count, order_count_total,
                order_count_accepted, order_count_completed, order_count_cancelled,
                order_count_unverified, order_count_unknown,
                order_count_business_usable, order_count_not_business_usable,
                latest_source_event_at, source_evidence_digest
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, aggregate_rule_version,
                   dwd_row_count, order_count_total,
                   order_count_accepted, order_count_completed, order_count_cancelled,
                   order_count_unverified, order_count_unknown,
                   order_count_business_usable, order_count_not_business_usable,
                   latest_source_event_at, source_evidence_digest
            FROM data_platform_poc.dws_meituan_order_status_daily
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwsMeituanOrderStatusDailyWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwsMeituanOrderStatusDailyWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwsMeituanOrderStatusDailyRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.statDate(), row.aggregateRuleVersion(),
                row.dwdRowCount(), row.orderCountTotal(),
                row.orderCountAccepted(), row.orderCountCompleted(), row.orderCountCancelled(),
                row.orderCountUnverified(), row.orderCountUnknown(),
                row.orderCountBusinessUsable(), row.orderCountNotBusinessUsable(),
                row.latestSourceEventAt(), row.sourceEvidenceDigest());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwsMeituanOrderStatusDailyRow> rows = jdbc.query(
                SELECT_SQL, rowMapper(), taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousDwsMeituanOrderStatusDailyException();
        }
        return ReadResult.found(rows.getFirst());
    }

    private static RowMapper<DwsMeituanOrderStatusDailyRow> rowMapper() {
        return (rs, rowNum) -> new DwsMeituanOrderStatusDailyRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("stat_date"),
                rs.getString("aggregate_rule_version"),
                rs.getLong("dwd_row_count"),
                rs.getLong("order_count_total"),
                rs.getLong("order_count_accepted"),
                rs.getLong("order_count_completed"),
                rs.getLong("order_count_cancelled"),
                rs.getLong("order_count_unverified"),
                rs.getLong("order_count_unknown"),
                rs.getLong("order_count_business_usable"),
                rs.getLong("order_count_not_business_usable"),
                rs.getString("latest_source_event_at"),
                rs.getString("source_evidence_digest"));
    }

    public record ReadResult(boolean present, DwsMeituanOrderStatusDailyRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("DWS_MEITUAN_ORDER_STATUS_DAILY_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwsMeituanOrderStatusDailyRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousDwsMeituanOrderStatusDailyException extends IllegalStateException {
        public AmbiguousDwsMeituanOrderStatusDailyException() {
            super("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_RESULT_AMBIGUOUS");
        }
    }
}
