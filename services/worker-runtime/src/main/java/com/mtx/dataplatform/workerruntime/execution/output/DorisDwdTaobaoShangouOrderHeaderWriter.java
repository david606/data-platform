package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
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
public final class DorisDwdTaobaoShangouOrderHeaderWriter {

    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.dwd_taobao_shangou_order_header (
                task_id, attempt_id, fencing_token, claim_generation,
                order_id, shop_id, source_app_id, raw_order_status,
                status_mapping_rule, status_mapping_evidence, total_price_cent,
                amount_unit, amount_semantics, amount_evidence, join_rule,
                source_217_dataset_version_id, source_217_task_id, source_217_attempt_id,
                source_217_fencing_token, source_217_claim_generation, source_217_content_digest,
                source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, shop_id, source_app_id, raw_order_status,
                   status_mapping_rule, status_mapping_evidence, total_price_cent,
                   amount_unit, amount_semantics, amount_evidence, join_rule,
                   source_217_dataset_version_id, source_217_task_id, source_217_attempt_id,
                   source_217_fencing_token, source_217_claim_generation, source_217_content_digest,
                   source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                   source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            FROM data_platform_poc.dwd_taobao_shangou_order_header
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwdTaobaoShangouOrderHeaderWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwdTaobaoShangouOrderHeaderWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwdTaobaoShangouOrderHeaderRow row) {
        jdbc.update(INSERT_SQL,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.shopId(), row.sourceAppId(), row.rawOrderStatus(),
                row.statusMappingRule(), row.statusMappingEvidence(), row.totalPriceCent(),
                row.amountUnit(), row.amountSemantics(), row.amountEvidence(), row.joinRule(),
                row.source217DatasetVersionId(), row.source217TaskId(), row.source217AttemptId(),
                row.source217FencingToken(), row.source217ClaimGeneration(), row.source217ContentDigest(),
                row.sourceDetailDatasetVersionId(), row.sourceDetailTaskId(), row.sourceDetailAttemptId(),
                row.sourceDetailFencingToken(), row.sourceDetailClaimGeneration(),
                row.sourceDetailContentDigest());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwdTaobaoShangouOrderHeaderRow> rows = jdbc.query(SELECT_SQL, rowMapper(),
                taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        if (rows.size() != 1) {
            throw new IllegalStateException("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_RESULT_AMBIGUOUS");
        }
        return ReadResult.found(rows.getFirst());
    }

    static RowMapper<DwdTaobaoShangouOrderHeaderRow> rowMapper() {
        return (rs, rowNum) -> new DwdTaobaoShangouOrderHeaderRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_id"), rs.getString("shop_id"), rs.getString("source_app_id"),
                rs.getString("raw_order_status"), rs.getString("status_mapping_rule"),
                rs.getString("status_mapping_evidence"), rs.getObject("total_price_cent", Long.class),
                rs.getString("amount_unit"), rs.getString("amount_semantics"),
                rs.getString("amount_evidence"), rs.getString("join_rule"),
                rs.getString("source_217_dataset_version_id"), rs.getString("source_217_task_id"),
                rs.getString("source_217_attempt_id"), rs.getString("source_217_fencing_token"),
                rs.getString("source_217_claim_generation"), rs.getString("source_217_content_digest"),
                rs.getString("source_detail_dataset_version_id"), rs.getString("source_detail_task_id"),
                rs.getString("source_detail_attempt_id"), rs.getString("source_detail_fencing_token"),
                rs.getString("source_detail_claim_generation"), rs.getString("source_detail_content_digest"));
    }

    public record ReadResult(boolean present, DwdTaobaoShangouOrderHeaderRow row) {
        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwdTaobaoShangouOrderHeaderRow row) {
            return new ReadResult(true, Objects.requireNonNull(row, "row"));
        }
    }
}
