package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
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
 * 美团订单 ODS 的 Doris 物理写入端口。
 *
 * <p>表名与列名固定在代码中，调用方不能传入 SQL 标识符。物理身份由完整 Claim 四元组构成；
 * 业务 {@code order_id} 不承担物理幂等职责（同一订单会因多次状态回调产生多条记录）。
 * 内容冲突由 Worker 的 MySQL 不可变登记先行阻断，本类只负责精确写入与按身份读取确认。</p>
 *
 * <p><b>与 {@link DorisOdsOrderWriter} / {@link DorisOdsPaymentWriter} 的关系</b>：三者结构对称，
 * 但物理表、列集合与摘要口径各不相同。刻意<b>不</b>抽象成「通用表写入器」：表名和列必须保持
 * 编译期固定，避免出现可注入的 SQL 标识符。这是既有设计选择，本类沿用。</p>
 *
 * <p><b>NULL 的读写</b>：可空列用 {@link JdbcTemplate} 的 {@code setObject(index, null)} 写入，
 * 读回用 {@code getObject(column, Long.class)}。这样「来源未提供」与「值为 0」在物理层可区分，
 * 不会因为 {@code getLong} 把 NULL 读成 0 而伪造业务事实。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisMeituanOrderWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_meituan_order (
                task_id, attempt_id, fencing_token, claim_generation,
                callback_type, order_id, source_app_id, poi_code, poi_name,
                raw_status, raw_pay_type,
                total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                item_count, order_created_at, source_event_at, source_updated_at,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code, poi_name,
                   raw_status, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisMeituanOrderWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisMeituanOrderWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsMeituanOrderRow row) {
        Objects.requireNonNull(row, "row");
        // 返回行数不是物理成功的最终证据；适配器必须随后按完整 Claim 身份读回确认。
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.callbackType(), row.orderId(), row.sourceAppId(), row.poiCode(), row.poiName(),
                row.rawStatus(), row.rawPayType(),
                row.totalAmountYuan(), row.originalAmountYuan(), row.shippingFeeYuan(),
                row.onlinePaymentCent(), row.poiReceiveCent(),
                row.logisticsFeeCent(), row.platformServiceFeeCent(),
                row.itemCount(), row.orderCreatedAt(), row.sourceEventAt(), row.sourceUpdatedAt(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsMeituanOrderRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsMeituanOrderException();
        }
        return ReadResult.found(rows.getFirst());
    }

    private static RowMapper<OdsMeituanOrderRow> rowMapper() {
        return (rs, rowNum) -> new OdsMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("callback_type"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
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
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsMeituanOrderRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_MEITUAN_ORDER_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsMeituanOrderRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsMeituanOrderException extends IllegalStateException {
        public AmbiguousOdsMeituanOrderException() {
            super("DORIS_ODS_MEITUAN_ORDER_RESULT_AMBIGUOUS");
        }
    }
}
