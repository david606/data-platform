package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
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
 * 京东 newOrder 观察 ODS 的 Doris 物理写入端口。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisJdNewOrderWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_jd_new_order (
                task_id, attempt_id, fencing_token, claim_generation,
                bill_id, source_status, source_timestamp, message_type, app_key, encrypted,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   bill_id, source_status, source_timestamp, message_type, app_key, encrypted,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_jd_new_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisJdNewOrderWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisJdNewOrderWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsJdNewOrderRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.billId(), row.sourceStatus(), row.sourceTimestamp(), row.messageType(),
                row.appKey(), row.encrypted(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsJdNewOrderRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsJdNewOrderException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsJdNewOrderRow> rowMapper() {
        return (rs, rowNum) -> new OdsJdNewOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("bill_id"),
                rs.getString("source_status"),
                rs.getString("source_timestamp"),
                rs.getString("message_type"),
                rs.getString("app_key"),
                rs.getString("encrypted"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsJdNewOrderRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_JD_NEW_ORDER_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsJdNewOrderRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsJdNewOrderException extends IllegalStateException {
        public AmbiguousOdsJdNewOrderException() {
            super("DORIS_ODS_JD_NEW_ORDER_RESULT_AMBIGUOUS");
        }
    }
}
