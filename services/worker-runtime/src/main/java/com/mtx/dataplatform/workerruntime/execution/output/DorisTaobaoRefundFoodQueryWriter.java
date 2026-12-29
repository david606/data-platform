package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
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
 * 淘宝闪购退款商品累计查询 ODS 的 Doris 物理写入端口。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisTaobaoRefundFoodQueryWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_taobao_refund_food_query (
                task_id, attempt_id, fencing_token, claim_generation,
                order_id, trigger_notify_type, trigger_source_event_id, order_anchor_source_event_id,
                trigger_request_id, source_app_id, query_action, query_result_seq,
                queried_at, query_http_status, goods_list_json, query_response_json, result_summary,
                query_response_sha256, input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, trigger_notify_type, trigger_source_event_id, order_anchor_source_event_id,
                   trigger_request_id, source_app_id, query_action, query_result_seq,
                   queried_at, query_http_status, goods_list_json, query_response_json, result_summary,
                   query_response_sha256, input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_taobao_refund_food_query
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisTaobaoRefundFoodQueryWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisTaobaoRefundFoodQueryWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsTaobaoRefundFoodQueryRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.triggerNotifyType(), row.triggerSourceEventId(),
                row.orderAnchorSourceEventId(), row.triggerRequestId(), row.sourceAppId(),
                row.queryAction(), row.queryResultSeq(), row.queriedAt(), row.queryHttpStatus(),
                row.goodsListJson(), row.queryResponseJson(), row.resultSummary(),
                row.queryResponseSha256(), row.inputRef(), row.inputVersion(),
                row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsTaobaoRefundFoodQueryRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsTaobaoRefundFoodQueryException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsTaobaoRefundFoodQueryRow> rowMapper() {
        return (rs, rowNum) -> new OdsTaobaoRefundFoodQueryRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("trigger_notify_type"),
                rs.getString("trigger_source_event_id"),
                rs.getString("order_anchor_source_event_id"),
                rs.getString("trigger_request_id"),
                rs.getString("source_app_id"),
                rs.getString("query_action"),
                rs.getLong("query_result_seq"),
                rs.getString("queried_at"),
                rs.getString("query_http_status"),
                rs.getString("goods_list_json"),
                rs.getString("query_response_json"),
                rs.getString("result_summary"),
                rs.getString("query_response_sha256"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsTaobaoRefundFoodQueryRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_TAOBAO_REFUND_FOOD_QUERY_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsTaobaoRefundFoodQueryRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsTaobaoRefundFoodQueryException extends IllegalStateException {
        public AmbiguousOdsTaobaoRefundFoodQueryException() {
            super("DORIS_ODS_TAOBAO_REFUND_FOOD_QUERY_RESULT_AMBIGUOUS");
        }
    }
}
