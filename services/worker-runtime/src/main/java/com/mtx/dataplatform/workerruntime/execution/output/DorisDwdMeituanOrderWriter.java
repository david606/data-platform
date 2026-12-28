package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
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
 * DWD 美团订单的 Doris 物理写入端口。
 *
 * <p>与 {@link DorisMeituanOrderWriter} 结构对称：表名与列名在代码中固定，
 * 调用方不能传入 SQL 标识符。物理身份同样是 Claim 四元组。</p>
 *
 * <p><b>可空列读写</b>：{@code online_payment_cent} 等 4 个分值列与 {@code poi_name}、
 * {@code source_updated_at} 用 {@code setObject(index, null)} 写入、{@code getObject(..., Long.class)}
 * 读回，保证「来源未提供」与「值为 0」在物理层可区分。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwdMeituanOrderWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dwd_meituan_order (
                task_id, attempt_id, fencing_token, claim_generation,
                order_id, source_app_id, poi_code, poi_name,
                raw_status, order_status, status_mapping_evidence, raw_pay_type,
                total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                item_count, order_created_at, source_event_at, source_updated_at,
                source_task_id, source_attempt_id, source_raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, source_app_id, poi_code, poi_name,
                   raw_status, order_status, status_mapping_evidence, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dwd_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwdMeituanOrderWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwdMeituanOrderWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwdMeituanOrderRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.sourceAppId(), row.poiCode(), row.poiName(),
                row.rawStatus(), row.orderStatus(), row.statusMappingEvidence(), row.rawPayType(),
                row.totalAmountYuan(), row.originalAmountYuan(), row.shippingFeeYuan(),
                row.onlinePaymentCent(), row.poiReceiveCent(),
                row.logisticsFeeCent(), row.platformServiceFeeCent(),
                row.itemCount(), row.orderCreatedAt(), row.sourceEventAt(), row.sourceUpdatedAt(),
                row.sourceTaskId(), row.sourceAttemptId(), row.sourceRawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwdMeituanOrderRow> rows = jdbc.query(
                SELECT_SQL, rowMapper(), taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousDwdMeituanOrderException();
        }
        return ReadResult.found(rows.getFirst());
    }

    private static RowMapper<DwdMeituanOrderRow> rowMapper() {
        return (rs, rowNum) -> new DwdMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("raw_pay_type"),
                rs.getString("total_amount_yuan"),
                rs.getString("original_amount_yuan"),
                rs.getString("shipping_fee_yuan"),
                // 可空列必须用 getObject：getLong 会把 NULL 静默读成 0，等于伪造金额。
                rs.getObject("online_payment_cent", Long.class),
                rs.getObject("poi_receive_cent", Long.class),
                rs.getObject("logistics_fee_cent", Long.class),
                rs.getObject("platform_service_fee_cent", Long.class),
                rs.getInt("item_count"),
                rs.getString("order_created_at"),
                rs.getString("source_event_at"),
                rs.getString("source_updated_at"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }

    public record ReadResult(boolean present, DwdMeituanOrderRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("DWD_MEITUAN_ORDER_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwdMeituanOrderRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousDwdMeituanOrderException extends IllegalStateException {
        public AmbiguousDwdMeituanOrderException() {
            super("DORIS_DWD_MEITUAN_ORDER_RESULT_AMBIGUOUS");
        }
    }
}
