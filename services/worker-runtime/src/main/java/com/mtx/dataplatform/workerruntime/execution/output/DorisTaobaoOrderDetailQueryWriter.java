package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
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
 * 淘宝闪购订单详情查询 ODS 的 Doris 物理写入端口。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisTaobaoOrderDetailQueryWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.ods_taobao_order_detail_query (
                task_id, attempt_id, fencing_token, claim_generation,
                order_id, trigger_source_event_id, trigger_request_id, source_app_id,
                query_action, queried_at, query_http_status, query_response_json, query_response_sha256,
                input_ref, input_version, input_content_type, raw_payload_sha256
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, trigger_source_event_id, trigger_request_id, source_app_id,
                   query_action, queried_at, query_http_status, query_response_json, query_response_sha256,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_taobao_order_detail_query
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisTaobaoOrderDetailQueryWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisTaobaoOrderDetailQueryWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(OdsTaobaoOrderDetailQueryRow row) {
        Objects.requireNonNull(row, "row");
        jdbc.update(
                INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.triggerSourceEventId(), row.triggerRequestId(), row.sourceAppId(),
                row.queryAction(), row.queriedAt(), row.queryHttpStatus(),
                row.queryResponseJson(), row.queryResponseSha256(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<OdsTaobaoOrderDetailQueryRow> rows = jdbc.query(
                SELECT_SQL,
                rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOdsTaobaoOrderDetailQueryException();
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<OdsTaobaoOrderDetailQueryRow> rowMapper() {
        return (rs, rowNum) -> new OdsTaobaoOrderDetailQueryRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("trigger_source_event_id"),
                rs.getString("trigger_request_id"),
                rs.getString("source_app_id"),
                rs.getString("query_action"),
                rs.getString("queried_at"),
                rs.getString("query_http_status"),
                rs.getString("query_response_json"),
                rs.getString("query_response_sha256"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record ReadResult(boolean present, OdsTaobaoOrderDetailQueryRow row) {
        public ReadResult {
            if (present != (row != null)) {
                throw new IllegalArgumentException("ODS_TAOBAO_ORDER_DETAIL_QUERY_READ_RESULT_INVALID");
            }
        }

        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(OdsTaobaoOrderDetailQueryRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }

    public static final class AmbiguousOdsTaobaoOrderDetailQueryException extends IllegalStateException {
        public AmbiguousOdsTaobaoOrderDetailQueryException() {
            super("DORIS_ODS_TAOBAO_ORDER_DETAIL_QUERY_RESULT_AMBIGUOUS");
        }
    }
}
