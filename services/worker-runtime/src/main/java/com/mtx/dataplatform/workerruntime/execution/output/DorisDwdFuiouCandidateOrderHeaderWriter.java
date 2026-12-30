package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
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
public final class DorisDwdFuiouCandidateOrderHeaderWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dwd_fuiou_candidate_order_header (
                task_id, attempt_id, fencing_token, claim_generation,
                order_no, shop_id, mchnt_cd, source_order_type, channel_type, push_type,
                raw_order_state, order_amt, pay_amt, amount_unit, crt_tm, time_epoch, dine_in_rule,
                ods_dataset_version_id, ods_content_digest
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_no, shop_id, mchnt_cd, source_order_type, channel_type, push_type,
                   raw_order_state, order_amt, pay_amt, amount_unit, crt_tm, time_epoch, dine_in_rule,
                   ods_dataset_version_id, ods_content_digest
            FROM data_platform_poc.dwd_fuiou_candidate_order_header
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwdFuiouCandidateOrderHeaderWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwdFuiouCandidateOrderHeaderWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwdFuiouCandidateOrderHeaderRow row) {
        jdbc.update(INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderNo(), row.shopId(), row.mchntCd(), row.sourceOrderType(),
                row.channelType(), row.pushType(), row.rawOrderState(),
                row.orderAmt(), row.payAmt(), row.amountUnit(), row.crtTm(),
                row.timeEpoch(), row.dineInRule(),
                row.odsDatasetVersionId(), row.odsContentDigest());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwdFuiouCandidateOrderHeaderRow> rows = jdbc.query(SELECT_SQL, rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new IllegalStateException("DORIS_DWD_FUIOU_CANDIDATE_ORDER_HEADER_RESULT_AMBIGUOUS");
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<DwdFuiouCandidateOrderHeaderRow> rowMapper() {
        return (rs, rowNum) -> new DwdFuiouCandidateOrderHeaderRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_no"), rs.getString("shop_id"), rs.getString("mchnt_cd"),
                rs.getString("source_order_type"), rs.getString("channel_type"),
                rs.getString("push_type"), rs.getString("raw_order_state"),
                rs.getString("order_amt"), rs.getString("pay_amt"), rs.getString("amount_unit"),
                rs.getString("crt_tm"), rs.getString("time_epoch"), rs.getString("dine_in_rule"),
                rs.getString("ods_dataset_version_id"), rs.getString("ods_content_digest"));
    }

    public record ReadResult(boolean present, DwdFuiouCandidateOrderHeaderRow row) {
        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwdFuiouCandidateOrderHeaderRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }
}
