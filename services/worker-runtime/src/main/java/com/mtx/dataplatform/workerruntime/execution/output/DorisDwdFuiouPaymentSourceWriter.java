package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;

@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwdFuiouPaymentSourceWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dwd_fuiou_payment_source (
                task_id, attempt_id, fencing_token, claim_generation,
                pay_ssn, pay_tm, mchnt_cd, pay_state, fy_settle, pay_amt, order_no,
                order_association_kind, source_input_ref, source_input_version, source_raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, fy_settle, pay_amt, order_no,
                   order_association_kind, source_input_ref, source_input_version, source_raw_payload_sha256
            FROM data_platform_poc.dwd_fuiou_payment_source
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwdFuiouPaymentSourceWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwdFuiouPaymentSourceWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwdFuiouPaymentSourceRow row) {
        jdbc.update(INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.paySsn(), row.payTm(), row.mchntCd(), row.payState(), row.fySettle(),
                row.payAmt(), row.orderNo(), row.orderAssociationKind(),
                row.sourceInputRef(), row.sourceInputVersion(), row.sourceRawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwdFuiouPaymentSourceRow> rows = jdbc.query(SELECT_SQL, rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new IllegalStateException("DORIS_DWD_FUIOU_PAYMENT_SOURCE_RESULT_AMBIGUOUS");
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<DwdFuiouPaymentSourceRow> rowMapper() {
        return (rs, rowNum) -> new DwdFuiouPaymentSourceRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("pay_ssn"), rs.getString("pay_tm"), rs.getString("mchnt_cd"),
                rs.getString("pay_state"), rs.getString("fy_settle"), rs.getString("pay_amt"),
                rs.getString("order_no"), rs.getString("order_association_kind"),
                rs.getString("source_input_ref"), rs.getString("source_input_version"),
                rs.getString("source_raw_payload_sha256"));
    }

    public record ReadResult(boolean present, DwdFuiouPaymentSourceRow row) {
        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwdFuiouPaymentSourceRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }
}
