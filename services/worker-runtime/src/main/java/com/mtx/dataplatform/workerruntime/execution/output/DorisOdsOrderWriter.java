package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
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
 * ODS Order POC V1 的 Doris 物理写入端口。
 *
 * <p>表名和列名固定在代码中，调用方不能传入 SQL 标识符。物理身份由完整 Claim
 * 四元组构成；业务 order_id 不承担物理幂等职责。内容冲突由 Worker 的 MySQL
 * 不可变登记先行阻断，本类只负责精确写入和按身份读取确认。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisOdsOrderWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_order_poc (
                task_id, attempt_id, fencing_token, claim_generation,
                order_id, input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_order_poc
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisOdsOrderWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisOdsOrderWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsOrderPocRow row) {
        Objects.requireNonNull(row, "row");
        // 返回行数不是物理成功的最终证据；适配器必须随后按完整 Claim 身份读回确认。
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.inputRef(), row.inputVersion(), row.inputContentType(),
                row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsOrderPocRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsOrderException();
        }
        return ReadResult.found(rows.getFirst());
    }

    private static RowMapper<OdsOrderPocRow> rowMapper() {
        return (rs, rowNum) -> new OdsOrderPocRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsOrderPocRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_ORDER_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsOrderPocRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsOrderException extends IllegalStateException {
        public AmbiguousOdsOrderException() {
            super("DORIS_ODS_ORDER_RESULT_AMBIGUOUS");
        }
    }
}
