package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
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
 * 美团出餐 ODS 的 Doris 物理写入端口。
 *
 * <p>表名与列名固定在代码中。物理身份由完整 Claim 四元组构成；
 * 业务 {@code order_id} 不承担物理幂等职责（同一订单的 855 与 969 会产生两行）。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisMeituanMealWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_meituan_meal (
                task_id, attempt_id, fencing_token, claim_generation,
                callback_type, order_id, source_app_id, poi_code,
                food_done_status, on_time_status, not_on_time_reason_type, meal_updated_at,
                raw_source, wm_order_id_view, source_event_at,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code,
                   food_done_status, on_time_status, not_on_time_reason_type, meal_updated_at,
                   raw_source, wm_order_id_view, source_event_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_meal
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisMeituanMealWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisMeituanMealWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsMeituanMealRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.callbackType(), row.orderId(), row.sourceAppId(), row.poiCode(),
                row.foodDoneStatus(), row.onTimeStatus(), row.notOnTimeReasonType(), row.mealUpdatedAt(),
                row.rawSource(), row.wmOrderIdView(), row.sourceEventAt(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsMeituanMealRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsMeituanMealException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsMeituanMealRow> rowMapper() {
        return (rs, rowNum) -> new OdsMeituanMealRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("callback_type"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("food_done_status"),
                rs.getString("on_time_status"),
                rs.getString("not_on_time_reason_type"),
                rs.getString("meal_updated_at"),
                rs.getString("raw_source"),
                rs.getString("wm_order_id_view"),
                rs.getString("source_event_at"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsMeituanMealRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_MEITUAN_MEAL_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsMeituanMealRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsMeituanMealException extends IllegalStateException {
        public AmbiguousOdsMeituanMealException() {
            super("DORIS_ODS_MEITUAN_MEAL_RESULT_AMBIGUOUS");
        }
    }
}
