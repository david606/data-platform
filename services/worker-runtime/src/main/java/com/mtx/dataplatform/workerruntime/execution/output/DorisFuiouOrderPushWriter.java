package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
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
 * 富友订单推送观察 ODS 的 Doris 物理写入端口。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisFuiouOrderPushWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_fuiou_order_push (
                task_id, attempt_id, fencing_token, claim_generation,
                order_no, order_type, push_type, rec_upd_tm, mchnt_cd,
                shop_id, order_state, order_amt, pay_amt, crt_tm, channel_type, pay_ssn,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_no, order_type, push_type, rec_upd_tm, mchnt_cd,
                   shop_id, order_state, order_amt, pay_amt, crt_tm, channel_type, pay_ssn,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_fuiou_order_push
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisFuiouOrderPushWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisFuiouOrderPushWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsFuiouOrderPushRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderNo(), row.orderType(), row.pushType(), row.recUpdTm(), row.mchntCd(),
                row.shopId(), row.orderState(), row.orderAmt(), row.payAmt(), row.crtTm(),
                row.channelType(), row.paySsn(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsFuiouOrderPushRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsFuiouOrderPushException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsFuiouOrderPushRow> rowMapper() {
        return (rs, rowNum) -> new OdsFuiouOrderPushRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_no"),
                rs.getString("order_type"),
                rs.getString("push_type"),
                rs.getString("rec_upd_tm"),
                rs.getString("mchnt_cd"),
                rs.getString("shop_id"),
                rs.getString("order_state"),
                rs.getString("order_amt"),
                rs.getString("pay_amt"),
                rs.getString("crt_tm"),
                rs.getString("channel_type"),
                rs.getString("pay_ssn"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsFuiouOrderPushRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_FUIOU_ORDER_PUSH_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsFuiouOrderPushRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsFuiouOrderPushException extends IllegalStateException {
        public AmbiguousOdsFuiouOrderPushException() {
            super("DORIS_ODS_FUIOU_ORDER_PUSH_RESULT_AMBIGUOUS");
        }
    }
}
