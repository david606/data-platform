package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.doris.DorisIntegrationTestTarget;
import com.mtx.dataplatform.workerruntime.execution.LocalWorkerOutputWriter;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 Doris 上的商品明细 Claim 批次写入。未设置 {@code DORIS_IT_ENABLED=true} 时跳过。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisDwdTaobaoShangouOrderItemWriterIntegrationTest {

    private HikariDataSource dataSource;
    private JdbcTemplate jdbc;
    private DorisDwdTaobaoShangouOrderItemWriter writer;
    private String taskId;

    @BeforeEach
    void setUp() {
        DorisIntegrationTestTarget target = DorisIntegrationTestTarget.fromEnvironment(System.getenv());
        dataSource = new HikariDataSource();
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setJdbcUrl(System.getenv(DorisIntegrationTestTarget.URL_VARIABLE));
        dataSource.setUsername(targetUsername());
        dataSource.setPassword(System.getenv().getOrDefault(DorisIntegrationTestTarget.PASSWORD_VARIABLE, ""));
        dataSource.setMaximumPoolSize(2);
        jdbc = new JdbcTemplate(dataSource);
        writer = new DorisDwdTaobaoShangouOrderItemWriter(dataSource);
        taskId = "itemrel" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @AfterEach
    void tearDown() {
        if (jdbc != null && taskId != null) {
            jdbc.update("DELETE FROM data_platform_poc.dwd_taobao_shangou_order_item WHERE task_id = ?", taskId);
        }
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void writesReadsRetriesAndRejectsConflicts() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = batchForTask(taskId);

        writer.write(batch);
        DorisDwdTaobaoShangouOrderItemWriter.ReadResult first = writer.read(
                taskId, batch.rows().getFirst().attemptId(),
                batch.rows().getFirst().fencingToken(), batch.rows().getFirst().claimGeneration());
        assertThat(first.present()).isTrue();
        assertThat(first.batch()).isEqualTo(batch);
        assertThat(countRows()).isEqualTo(6);

        writer.write(batch);
        assertThat(countRows()).isEqualTo(6);

        DwdTaobaoShangouOrderItemBatch conflict = conflictBatch(batch);
        assertThatThrownBy(() -> writer.write(conflict))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThat(writer.read(
                taskId, batch.rows().getFirst().attemptId(),
                batch.rows().getFirst().fencingToken(), batch.rows().getFirst().claimGeneration()).batch())
                .isEqualTo(batch);
    }

    @Test
    void recoversPartialClaimWithoutPublishingIncompleteBatch() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = batchForTask(taskId);
        insertRowsDirectly(batch.rows().subList(0, 2));
        assertThat(countRows()).isEqualTo(2);
        assertThat(writer.read(
                taskId, batch.rows().getFirst().attemptId(),
                batch.rows().getFirst().fencingToken(), batch.rows().getFirst().claimGeneration()).batch().rowCount())
                .isEqualTo(2);

        writer.write(batch);

        DorisDwdTaobaoShangouOrderItemWriter.ReadResult recovered = writer.read(
                taskId, batch.rows().getFirst().attemptId(),
                batch.rows().getFirst().fencingToken(), batch.rows().getFirst().claimGeneration());
        assertThat(recovered.present()).isTrue();
        assertThat(recovered.batch()).isEqualTo(batch);
        assertThat(countRows()).isEqualTo(6);
    }

    @Test
    void multiRowInsertFailureLeavesNoPartialRows() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = batchForTask(taskId);
        DwdTaobaoShangouOrderItemRow first = batch.rows().getFirst();
        Object[] args = new Object[2 * DorisDwdTaobaoShangouOrderItemWriter.COLUMN_COUNT];
        copy(args, 0, bind(first));
        Object[] broken = bind(first);
        broken[4] = "broken-row";
        broken[5] = null;
        broken[6] = 1;
        copy(args, DorisDwdTaobaoShangouOrderItemWriter.COLUMN_COUNT, broken);

        assertThatThrownBy(() -> jdbc.update(DorisDwdTaobaoShangouOrderItemWriter.insertSql(2), args))
                .isInstanceOf(RuntimeException.class);
        assertThat(countRows()).isZero();
        assertThat(writer.read(
                taskId, first.attemptId(), first.fencingToken(), first.claimGeneration()).present())
                .isFalse();
    }

    private void insertRowsDirectly(List<DwdTaobaoShangouOrderItemRow> rows) {
        Object[] args = new Object[rows.size() * DorisDwdTaobaoShangouOrderItemWriter.COLUMN_COUNT];
        int offset = 0;
        for (DwdTaobaoShangouOrderItemRow row : rows) {
            offset = copy(args, offset, bind(row));
        }
        jdbc.update(DorisDwdTaobaoShangouOrderItemWriter.insertSql(rows.size()), args);
    }

    private int countRows() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM data_platform_poc.dwd_taobao_shangou_order_item WHERE task_id = ?",
                Integer.class, taskId);
        return count == null ? 0 : count;
    }

    private DwdTaobaoShangouOrderItemBatch batchForTask(String claimTaskId) throws Exception {
        DwdTaobaoShangouOrderItemBatch sample = DwdTaobaoShangouOrderItemClaimWritePlanTest.sampleBatch();
        List<DwdTaobaoShangouOrderItemRow> rows = new ArrayList<>();
        for (DwdTaobaoShangouOrderItemRow row : sample.rows()) {
            rows.add(new DwdTaobaoShangouOrderItemRow(
                    claimTaskId, row.attemptId(), row.fencingToken(), row.claimGeneration(),
                    row.itemLineKey(), row.orderId(), row.itemSeq(), row.parentItemLineKey(),
                    row.itemType(), row.itemTypeRule(), row.itemTypeEvidence(),
                    row.platformItemIdRaw(), row.platformSkuIdRaw(), row.uniqueIdRaw(),
                    row.rawFoodType(), row.rawGroupType(),
                    row.quantity(), row.unitPrice(), row.lineAmount(), row.userPayAmount(),
                    row.ownsOrderAmount(), row.amountUnit(), row.amountSemantics(),
                    row.amountEvidence(), row.joinRule(),
                    row.sourceHeaderDatasetVersionId(), row.sourceHeaderTaskId(), row.sourceHeaderAttemptId(),
                    row.sourceHeaderFencingToken(), row.sourceHeaderClaimGeneration(),
                    row.sourceHeaderContentDigest(),
                    row.sourceDetailDatasetVersionId(), row.sourceDetailTaskId(), row.sourceDetailAttemptId(),
                    row.sourceDetailFencingToken(), row.sourceDetailClaimGeneration(),
                    row.sourceDetailContentDigest()));
        }
        return new DwdTaobaoShangouOrderItemBatch(rows);
    }

    private static DwdTaobaoShangouOrderItemBatch conflictBatch(DwdTaobaoShangouOrderItemBatch batch) {
        List<DwdTaobaoShangouOrderItemRow> rows = new ArrayList<>(batch.rows());
        rows.set(0, DwdTaobaoShangouOrderItemClaimWritePlanTest.withLineAmount(rows.getFirst(), "13.500000"));
        return new DwdTaobaoShangouOrderItemBatch(rows);
    }

    private static Object[] bind(DwdTaobaoShangouOrderItemRow row) {
        return new Object[] {
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(), row.itemLineKey(),
                row.orderId(), row.itemSeq(), row.parentItemLineKey(), row.itemType(),
                row.itemTypeRule(), row.itemTypeEvidence(),
                row.platformItemIdRaw(), row.platformSkuIdRaw(), row.uniqueIdRaw(),
                row.rawFoodType(), row.rawGroupType(),
                row.quantity(), row.unitPrice(), row.lineAmount(), row.userPayAmount(),
                row.ownsOrderAmount(),
                row.amountUnit(), row.amountSemantics(), row.amountEvidence(), row.joinRule(),
                row.sourceHeaderDatasetVersionId(), row.sourceHeaderTaskId(), row.sourceHeaderAttemptId(),
                row.sourceHeaderFencingToken(), row.sourceHeaderClaimGeneration(), row.sourceHeaderContentDigest(),
                row.sourceDetailDatasetVersionId(), row.sourceDetailTaskId(), row.sourceDetailAttemptId(),
                row.sourceDetailFencingToken(), row.sourceDetailClaimGeneration(), row.sourceDetailContentDigest()
        };
    }

    private static int copy(Object[] target, int offset, Object[] source) {
        System.arraycopy(source, 0, target, offset, source.length);
        return offset + source.length;
    }

    private static String targetUsername() {
        String username = System.getenv(DorisIntegrationTestTarget.USERNAME_VARIABLE);
        if (username == null || username.isBlank()) {
            throw new IllegalStateException("缺少环境变量 " + DorisIntegrationTestTarget.USERNAME_VARIABLE);
        }
        return username;
    }
}
