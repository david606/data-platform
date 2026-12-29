package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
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
public final class DorisDwdFuiouRefundSourceWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dwd_fuiou_refund_source (
                task_id, attempt_id, fencing_token, claim_generation,
                pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                fy_settle, pay_amt, order_no, order_association_kind,
                original_dataset_version_id, original_task_id, original_attempt_id,
                original_fencing_token, original_claim_generation, original_content_digest,
                source_input_ref, source_input_version, source_raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                   fy_settle, pay_amt, order_no, order_association_kind,
                   original_dataset_version_id, original_task_id, original_attempt_id,
                   original_fencing_token, original_claim_generation, original_content_digest,
                   source_input_ref, source_input_version, source_raw_payload_sha256
            FROM data_platform_poc.dwd_fuiou_refund_source
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwdFuiouRefundSourceWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwdFuiouRefundSourceWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwdFuiouRefundSourceRow row) {
        jdbc.update(INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.paySsn(), row.payTm(), row.mchntCd(), row.payState(), row.sourcePaySsn(),
                row.refundTm(), row.refundAmt(), row.fySettle(), row.payAmt(), row.orderNo(),
                row.orderAssociationKind(), row.originalDatasetVersionId(),
                row.originalTaskId(), row.originalAttemptId(), row.originalFencingToken(),
                row.originalClaimGeneration(), row.originalContentDigest(),
                row.sourceInputRef(), row.sourceInputVersion(), row.sourceRawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwdFuiouRefundSourceRow> rows = jdbc.query(SELECT_SQL, rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new IllegalStateException("DORIS_DWD_FUIOU_REFUND_SOURCE_RESULT_AMBIGUOUS");
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<DwdFuiouRefundSourceRow> rowMapper() {
        return (rs, rowNum) -> new DwdFuiouRefundSourceRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("pay_ssn"), rs.getString("pay_tm"), rs.getString("mchnt_cd"),
                rs.getString("pay_state"), rs.getString("source_pay_ssn"),
                rs.getString("refund_tm"), rs.getString("refund_amt"),
                rs.getString("fy_settle"), rs.getString("pay_amt"), rs.getString("order_no"),
                rs.getString("order_association_kind"), rs.getString("original_dataset_version_id"),
                rs.getString("original_task_id"), rs.getString("original_attempt_id"),
                rs.getString("original_fencing_token"), rs.getString("original_claim_generation"),
                rs.getString("original_content_digest"),
                rs.getString("source_input_ref"), rs.getString("source_input_version"),
                rs.getString("source_raw_payload_sha256"));
    }

    public record ReadResult(boolean present, DwdFuiouRefundSourceRow row) {
        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwdFuiouRefundSourceRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }
}
