package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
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
 * DIM 美团订单状态维度的 Doris 物理写入端口。
 *
 * <p>与 {@link DorisDwdMeituanOrderWriter} 结构对称：表名与列名在代码中固定，
 * 调用方不能传入 SQL 标识符。物理身份同样是 Claim 四元组。</p>
 *
 * <p><b>本表无空值列</b>，因此读写都用直接取值方法；{@code business_usable} 用
 * {@code getBoolean} 读回 Doris {@code BOOLEAN}，与规范化字节中的 {@code "true"} / {@code "false"} 一致。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDimMeituanOrderStatusWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dim_meituan_order_status (
                task_id, attempt_id, fencing_token, claim_generation,
                raw_status, order_status, status_mapping_evidence, status_description,
                business_usable, spec_reference, mapping_rule_version,
                source_task_id, source_attempt_id, source_raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   raw_status, order_status, status_mapping_evidence, status_description,
                   business_usable, spec_reference, mapping_rule_version,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dim_meituan_order_status
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDimMeituanOrderStatusWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDimMeituanOrderStatusWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DimMeituanOrderStatusRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.rawStatus(), row.orderStatus(), row.statusMappingEvidence(), row.statusDescription(),
                row.businessUsable(), row.specReference(), row.mappingRuleVersion(),
                row.sourceTaskId(), row.sourceAttemptId(), row.sourceRawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DimMeituanOrderStatusRow> rows = jdbc.query(
                SELECT_SQL, rowMapper(), taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousDimMeituanOrderStatusException();
        }
        return ReadResult.found(rows.getFirst());
    }

    private static RowMapper<DimMeituanOrderStatusRow> rowMapper() {
        return (rs, rowNum) -> new DimMeituanOrderStatusRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("status_description"),
                rs.getBoolean("business_usable"),
                rs.getString("spec_reference"),
                rs.getString("mapping_rule_version"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }

    public record ReadResult(boolean present, DimMeituanOrderStatusRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("DIM_MEITUAN_ORDER_STATUS_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DimMeituanOrderStatusRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousDimMeituanOrderStatusException extends IllegalStateException {
        public AmbiguousDimMeituanOrderStatusException() {
            super("DORIS_DIM_MEITUAN_ORDER_STATUS_RESULT_AMBIGUOUS");
        }
    }
}
