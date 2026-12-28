package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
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
 * 美团非接单配送 ODS 的 Doris 物理写入端口。
 *
 * <p>表名与列名固定在代码中。物理身份由完整 Claim 四元组构成；
 * 业务 {@code order_id} 不承担物理幂等职责（同一订单的多次配送状态会产生多行）。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisMeituanDeliveryWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_meituan_delivery (
                task_id, attempt_id, fencing_token, claim_generation,
                callback_type, order_id, source_app_id, poi_code,
                raw_logistics_status, logistics_code,
                logistics_status_at, source_event_at,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code,
                   raw_logistics_status, logistics_code,
                   logistics_status_at, source_event_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_delivery
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisMeituanDeliveryWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisMeituanDeliveryWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsMeituanDeliveryRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.callbackType(), row.orderId(), row.sourceAppId(), row.poiCode(),
                row.rawLogisticsStatus(), row.logisticsCode(),
                row.logisticsStatusAt(), row.sourceEventAt(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsMeituanDeliveryRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsMeituanDeliveryException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsMeituanDeliveryRow> rowMapper() {
        return (rs, rowNum) -> new OdsMeituanDeliveryRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("callback_type"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("raw_logistics_status"),
                rs.getString("logistics_code"),
                rs.getString("logistics_status_at"),
                rs.getString("source_event_at"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsMeituanDeliveryRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_MEITUAN_DELIVERY_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsMeituanDeliveryRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsMeituanDeliveryException extends IllegalStateException {
        public AmbiguousOdsMeituanDeliveryException() {
            super("DORIS_ODS_MEITUAN_DELIVERY_RESULT_AMBIGUOUS");
        }
    }
}
