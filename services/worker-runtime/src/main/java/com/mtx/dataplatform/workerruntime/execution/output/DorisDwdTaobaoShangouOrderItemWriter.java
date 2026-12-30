package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.execution.LocalWorkerOutputWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * 淘宝闪购商品明细 DWD 的 Doris 多行写入端口。
 *
 * <p>一次 Claim 对应 N 条物理行。空 Claim 用单条多行 {@code INSERT} 写入整批；
 * 已有部分匹配行时只补缺失行。Unique Key Merge-on-Write 会覆盖同键旧值，因此写入前必须
 * 按整行内容核对，禁止把冲突行重插进去。</p>
 *
 * <p>读取按 Claim 四元组取回全部行。完整批次还原 {@link DwdTaobaoShangouOrderItemBatch}；
 * 不完整或无法构成合法批次时返回 {@link ReadResult#notFound()}，由写入路径继续恢复或冲突，
 * 避免把半成品当成已完成输出。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwdTaobaoShangouOrderItemWriter {

    private static final Logger log = LoggerFactory.getLogger(DorisDwdTaobaoShangouOrderItemWriter.class);

    static final String INSERT_COLUMNS = """
            INSERT INTO data_platform_poc.dwd_taobao_shangou_order_item (
                task_id, attempt_id, fencing_token, claim_generation, item_line_key,
                order_id, item_seq, parent_item_line_key, item_type, item_type_rule, item_type_evidence,
                platform_item_id_raw, platform_sku_id_raw, unique_id_raw, raw_food_type, raw_group_type,
                quantity, unit_price, line_amount, user_pay_amount, owns_order_amount,
                amount_unit, amount_semantics, amount_evidence, join_rule,
                source_header_dataset_version_id, source_header_task_id, source_header_attempt_id,
                source_header_fencing_token, source_header_claim_generation, source_header_content_digest,
                source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            ) VALUES """;

    static final String INSERT_SQL = INSERT_COLUMNS + rowPlaceholders();

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation, item_line_key,
                   order_id, item_seq, parent_item_line_key, item_type, item_type_rule, item_type_evidence,
                   platform_item_id_raw, platform_sku_id_raw, unique_id_raw, raw_food_type, raw_group_type,
                   quantity, unit_price, line_amount, user_pay_amount, owns_order_amount,
                   amount_unit, amount_semantics, amount_evidence, join_rule,
                   source_header_dataset_version_id, source_header_task_id, source_header_attempt_id,
                   source_header_fencing_token, source_header_claim_generation, source_header_content_digest,
                   source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                   source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            FROM data_platform_poc.dwd_taobao_shangou_order_item
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            ORDER BY item_seq ASC, item_line_key ASC
            """;

    static final int COLUMN_COUNT = 37;

    private final JdbcTemplate jdbc;

    @Autowired
    public DorisDwdTaobaoShangouOrderItemWriter(@Qualifier("dorisDataSource") DataSource dataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")));
    }

    DorisDwdTaobaoShangouOrderItemWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public void write(DwdTaobaoShangouOrderItemBatch batch) {
        Objects.requireNonNull(batch, "batch");
        DwdTaobaoShangouOrderItemRow first = batch.rows().getFirst();
        List<DwdTaobaoShangouOrderItemRow> existing = readRows(
                first.taskId(), first.attemptId(), first.fencingToken(), first.claimGeneration());
        DwdTaobaoShangouOrderItemClaimWritePlan.Plan plan =
                DwdTaobaoShangouOrderItemClaimWritePlan.of(existing, batch);
        if (plan.action() == DwdTaobaoShangouOrderItemClaimWritePlan.Action.CONFLICT) {
            throw new LocalWorkerOutputWriter.OutputConflictException(plan.conflictCode());
        }
        if (plan.action() == DwdTaobaoShangouOrderItemClaimWritePlan.Action.ALREADY_COMPLETE) {
            return;
        }
        if (!existing.isEmpty()) {
            log.warn("Recovering incomplete DWD Taobao order item Claim batch: taskId={}, attemptId={}, existingRows={}, missingRows={}",
                    first.taskId(), first.attemptId(), existing.size(), plan.rowsToInsert().size());
        }
        insertRows(plan.rowsToInsert());
    }

    public ReadResult read(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        List<DwdTaobaoShangouOrderItemRow> rows = readRows(taskId, attemptId, fencingToken, claimGeneration);
        if (rows.isEmpty()) {
            return ReadResult.notFound();
        }
        try {
            DwdTaobaoShangouOrderItemBatch batch = new DwdTaobaoShangouOrderItemBatch(rows);
            return ReadResult.found(batch);
        } catch (IllegalArgumentException exception) {
            // 半成品或损坏批次不能当成已完成输出；写入路径会按物理行恢复或冲突。
            return ReadResult.notFound();
        }
    }

    List<DwdTaobaoShangouOrderItemRow> readRows(
            String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return jdbc.query(SELECT_SQL, rowMapper(), taskId, attemptId, fencingToken, claimGeneration);
    }

    static String insertSql(int rowCount) {
        if (rowCount < 1) {
            throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_INSERT_ROWS_EMPTY");
        }
        StringBuilder sql = new StringBuilder(INSERT_COLUMNS);
        for (int i = 0; i < rowCount; i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(rowPlaceholders());
        }
        return sql.toString();
    }

    static RowMapper<DwdTaobaoShangouOrderItemRow> rowMapper() {
        return (rs, rowNum) -> new DwdTaobaoShangouOrderItemRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("item_line_key"), rs.getString("order_id"), rs.getInt("item_seq"),
                rs.getString("parent_item_line_key"), rs.getString("item_type"),
                rs.getString("item_type_rule"), rs.getString("item_type_evidence"),
                rs.getString("platform_item_id_raw"), rs.getString("platform_sku_id_raw"),
                rs.getString("unique_id_raw"), rs.getString("raw_food_type"), rs.getString("raw_group_type"),
                decimalText(rs.getBigDecimal("quantity")), decimalText(rs.getBigDecimal("unit_price")),
                decimalText(rs.getBigDecimal("line_amount")), decimalText(rs.getBigDecimal("user_pay_amount")),
                rs.getBoolean("owns_order_amount"),
                rs.getString("amount_unit"), rs.getString("amount_semantics"),
                rs.getString("amount_evidence"), rs.getString("join_rule"),
                rs.getString("source_header_dataset_version_id"), rs.getString("source_header_task_id"),
                rs.getString("source_header_attempt_id"), rs.getString("source_header_fencing_token"),
                rs.getString("source_header_claim_generation"), rs.getString("source_header_content_digest"),
                rs.getString("source_detail_dataset_version_id"), rs.getString("source_detail_task_id"),
                rs.getString("source_detail_attempt_id"), rs.getString("source_detail_fencing_token"),
                rs.getString("source_detail_claim_generation"), rs.getString("source_detail_content_digest"));
    }

    private void insertRows(List<DwdTaobaoShangouOrderItemRow> rows) {
        Object[] args = new Object[rows.size() * COLUMN_COUNT];
        int offset = 0;
        for (DwdTaobaoShangouOrderItemRow row : rows) {
            offset = bindRow(args, offset, row);
        }
        jdbc.update(insertSql(rows.size()), args);
    }

    private static int bindRow(Object[] args, int offset, DwdTaobaoShangouOrderItemRow row) {
        args[offset++] = row.taskId();
        args[offset++] = row.attemptId();
        args[offset++] = row.fencingToken();
        args[offset++] = row.claimGeneration();
        args[offset++] = row.itemLineKey();
        args[offset++] = row.orderId();
        args[offset++] = row.itemSeq();
        args[offset++] = row.parentItemLineKey();
        args[offset++] = row.itemType();
        args[offset++] = row.itemTypeRule();
        args[offset++] = row.itemTypeEvidence();
        args[offset++] = row.platformItemIdRaw();
        args[offset++] = row.platformSkuIdRaw();
        args[offset++] = row.uniqueIdRaw();
        args[offset++] = row.rawFoodType();
        args[offset++] = row.rawGroupType();
        args[offset++] = decimal(row.quantity());
        args[offset++] = decimal(row.unitPrice());
        args[offset++] = decimal(row.lineAmount());
        args[offset++] = decimal(row.userPayAmount());
        args[offset++] = row.ownsOrderAmount();
        args[offset++] = row.amountUnit();
        args[offset++] = row.amountSemantics();
        args[offset++] = row.amountEvidence();
        args[offset++] = row.joinRule();
        args[offset++] = row.sourceHeaderDatasetVersionId();
        args[offset++] = row.sourceHeaderTaskId();
        args[offset++] = row.sourceHeaderAttemptId();
        args[offset++] = row.sourceHeaderFencingToken();
        args[offset++] = row.sourceHeaderClaimGeneration();
        args[offset++] = row.sourceHeaderContentDigest();
        args[offset++] = row.sourceDetailDatasetVersionId();
        args[offset++] = row.sourceDetailTaskId();
        args[offset++] = row.sourceDetailAttemptId();
        args[offset++] = row.sourceDetailFencingToken();
        args[offset++] = row.sourceDetailClaimGeneration();
        args[offset++] = row.sourceDetailContentDigest();
        return offset;
    }

    private static String rowPlaceholders() {
        return "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static String decimalText(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    public record ReadResult(boolean present, DwdTaobaoShangouOrderItemBatch batch) {
        public static ReadResult notFound() {
            return new ReadResult(false, null);
        }

        public static ReadResult found(DwdTaobaoShangouOrderItemBatch batch) {
            return new ReadResult(true, Objects.requireNonNull(batch, "batch"));
        }
    }
}
