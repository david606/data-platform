package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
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
 * 富友支付推送观察 ODS 的 Doris 物理写入端口。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisFuiouPaymentPushWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_fuiou_payment_push (
                task_id, attempt_id, fencing_token, claim_generation,
                pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                fy_settle, acnt_no_info_list, pay_amt, order_no, raw_json,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                   fy_settle, acnt_no_info_list, pay_amt, order_no, raw_json,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_fuiou_payment_push
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisFuiouPaymentPushWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisFuiouPaymentPushWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsFuiouPaymentPushRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.paySsn(), row.payTm(), row.mchntCd(), row.payState(),
                row.sourcePaySsn(), row.refundTm(), row.refundAmt(),
                row.fySettle(), row.acntNoInfoList(), row.payAmt(), row.orderNo(), row.rawJson(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsFuiouPaymentPushRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsFuiouPaymentPushException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsFuiouPaymentPushRow> rowMapper() {
        return (rs, rowNum) -> new OdsFuiouPaymentPushRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("pay_ssn"),
                rs.getString("pay_tm"),
                rs.getString("mchnt_cd"),
                rs.getString("pay_state"),
                rs.getString("source_pay_ssn"),
                rs.getString("refund_tm"),
                rs.getString("refund_amt"),
                rs.getString("fy_settle"),
                rs.getString("acnt_no_info_list"),
                rs.getString("pay_amt"),
                rs.getString("order_no"),
                rs.getString("raw_json"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsFuiouPaymentPushRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_FUIOU_PAYMENT_PUSH_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsFuiouPaymentPushRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsFuiouPaymentPushException extends IllegalStateException {
        public AmbiguousOdsFuiouPaymentPushException() {
            super("DORIS_ODS_FUIOU_PAYMENT_PUSH_RESULT_AMBIGUOUS");
        }
    }
}
