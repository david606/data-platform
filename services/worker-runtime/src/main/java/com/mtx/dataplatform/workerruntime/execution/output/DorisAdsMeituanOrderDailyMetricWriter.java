package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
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
 * 美团订单日订单量 ADS 指标的 Doris 物理写入端口。
 *
 * <p>与 {@link DorisDwsMeituanOrderStatusDailyWriter} 结构对称：表名与列名在代码中固定，
 * 调用方不能传入 SQL 标识符。物理身份同样是 Claim 四元组。</p>
 *
 * <p><b>{@code insert} 只做精确插入，不实现「存在则更新」</b>：幂等判定由适配器按 Claim 四元组完成，
 * 因此<b>不覆盖历史记录</b> —— 同一 {@code stat_date} 的既有 ADS 行不会被新运行改写。</p>
 *
 * <p><b>本表零可空列</b>，因此读写都用严格入口：全部 {@code getLong} / {@code getString}，
 * 不存在「NULL 被读成 0」的风险。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisAdsMeituanOrderDailyMetricWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ads_meituan_order_daily_metric (
                task_id, attempt_id, fencing_token, claim_generation,
                stat_date, metric_rule_version,
                order_count_total, order_count_business_usable, order_count_not_business_usable,
                source_dws_row_count, source_dataset_id, source_aggregate_rule_version,
                source_dws_evidence_digest
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, metric_rule_version,
                   order_count_total, order_count_business_usable, order_count_not_business_usable,
                   source_dws_row_count, source_dataset_id, source_aggregate_rule_version,
                   source_dws_evidence_digest
            FROM data_platform_poc.ads_meituan_order_daily_metric
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisAdsMeituanOrderDailyMetricWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisAdsMeituanOrderDailyMetricWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(AdsMeituanOrderDailyMetricRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.statDate(), row.metricRuleVersion(),
                row.orderCountTotal(), row.orderCountBusinessUsable(),
                row.orderCountNotBusinessUsable(),
                row.sourceDwsRowCount(), row.sourceDatasetId(), row.sourceAggregateRuleVersion(),
                row.sourceDwsEvidenceDigest());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<AdsMeituanOrderDailyMetricRow> rows = jdbc.query(
                SELECT_SQL, rowMapper(), taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousAdsMeituanOrderDailyMetricException();
        }
        return ReadResult.found(rows.getFirst());
    }

    private static RowMapper<AdsMeituanOrderDailyMetricRow> rowMapper() {
        return (rs, rowNum) -> new AdsMeituanOrderDailyMetricRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("stat_date"),
                rs.getString("metric_rule_version"),
                rs.getLong("order_count_total"),
                rs.getLong("order_count_business_usable"),
                rs.getLong("order_count_not_business_usable"),
                rs.getLong("source_dws_row_count"),
                rs.getString("source_dataset_id"),
                rs.getString("source_aggregate_rule_version"),
                rs.getString("source_dws_evidence_digest"));
    }

    public record ReadResult(boolean present, AdsMeituanOrderDailyMetricRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ADS_MEITUAN_ORDER_DAILY_METRIC_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(AdsMeituanOrderDailyMetricRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousAdsMeituanOrderDailyMetricException extends IllegalStateException {
        public AmbiguousAdsMeituanOrderDailyMetricException() {
            super("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_RESULT_AMBIGUOUS");
        }
    }
}
