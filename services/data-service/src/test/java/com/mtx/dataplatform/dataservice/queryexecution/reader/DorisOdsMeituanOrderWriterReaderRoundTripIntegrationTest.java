package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderReadModel;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanOrderWriter;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Doris Writer → Reader 闭环集成测试（E5-06）：美团订单 ODS 可空列数据集。
 *
 * <p><b>为什么单独一个类</b>：{@code poc_events} 是零可空列的表，只能验证「业务键为 null 时
 * Reader 拒绝」；契约允许的真正 NULL <b>列</b>行为只能在 {@code ods_meituan_order} 上验证。
 * 本类因此用该表的真实 Writer / Reader 补齐「可空列 NULL 写入并读回仍是 NULL」这一项。</p>
 *
 * <p><b>验证对象是两个真实实现</b>：{@code worker-runtime} 的 {@link DorisMeituanOrderWriter}
 * 真实 {@code INSERT}，{@code data-service} 的 {@link DorisMeituanOrderPhysicalReader}
 * 真实 {@code SELECT} + {@code DESC} Schema 核验 + Manifest 证据核验。</p>
 *
 * <p><b>隔离边界</b>：库名必须恰为 {@code data_platform_poc}，表固定为 {@code ods_meituan_order}；
 * 每次运行生成新的 Claim 四元组，只读写自己创建的那一行，结束后按该 {@code task_id} 删除。
 * 不建表、不改表、不执行 DDL，不触碰其它任务的行与其它表。</p>
 *
 * <p>未设置 {@code DORIS_IT_ENABLED=true} 时整类跳过，不创建任何 Doris 连接。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisOdsMeituanOrderWriterReaderRoundTripIntegrationTest {

    private static final Duration CONNECTION_TIMEOUT = Duration.ofMillis(5000);
    private static final Duration READ_DEADLINE = Duration.ofSeconds(20);
    private static final long FENCING_TOKEN = 62L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    private static final String RAW_PAYLOAD_DIGEST = "c".repeat(64);

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris ODS 读写闭环集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            requirePocDatabase(url);
        }
    }

    // ------------------------------------------------------------------ 1. 正常写入并读取

    @Test
    void writesOneRowAndReadsItBackThroughTheGovernedReader() {
        String taskId = identity("ods1");
        OdsMeituanOrderRow row = rowWithAllNullablePresent(taskId, "attempt-ods-1", "ORDER-E506-RT-001");

        withDoris(taskId, session -> {
            session.writer().write(row);

            // Writer 侧按四段身份读回整行：证明 26 列全部落地且无错位。
            DorisMeituanOrderWriter.ReadResult writerRead = session.writer().read(
                    taskId, "attempt-ods-1", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(writerRead.present()).isTrue();
            assertThat(writerRead.row()).isEqualTo(row);

            // Reader 侧走完整链路：DESC Schema 核验 → SELECT → 内容摘要核验 → 投影。
            PhysicalReadResult result = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());

            assertThat(result.totalRows()).isEqualTo(1L);
            assertThat(result.rows()).containsExactly(projection(row));
        });
    }

    // ------------------------------------------------------------------ 2. NULL 列

    @Test
    void keepsContractNullableColumnsAsNullInsteadOfZeroOrEmptyString() {
        String taskId = identity("ods2");
        OdsMeituanOrderRow row = rowWithAllNullableNull(taskId, "attempt-ods-2", "ORDER-E506-NULL-001");

        withDoris(taskId, session -> {
            session.writer().write(row);

            // 物理层直接核验：六个可空列必须是 SQL NULL，而不是 0 或空串。
            Map<String, Object> raw = new JdbcTemplate(session.doris()).queryForMap("""
                    SELECT poi_name, online_payment_cent, poi_receive_cent,
                           logistics_fee_cent, platform_service_fee_cent, source_updated_at
                    FROM data_platform_poc.ods_meituan_order
                    WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                    """, taskId, "attempt-ods-2", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(raw.values()).as("可空列必须全部为 SQL NULL").containsOnlyNulls();

            PhysicalReadResult result = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());

            Map<String, Object> projected = result.rows().getFirst();
            // 关键：NULL 必须原样传到查询结果，不能被 getLong 静默读成 0。
            assertThat(projected)
                    .containsEntry("field.poi-name", null)
                    .containsEntry("field.online-payment-cent", null)
                    .containsEntry("field.poi-receive-cent", null)
                    .containsEntry("field.logistics-fee-cent", null)
                    .containsEntry("field.platform-service-fee-cent", null)
                    .containsEntry("field.source-updated-at", null);
            // 非空列不得被 NULL 传染。
            assertThat(projected).containsEntry("field.order-id", "ORDER-E506-NULL-001");
        });
    }

    @Test
    void distinguishesNullFromZeroOnTheSameNullableColumn() {
        String taskIdNull = identity("ods3a");
        String taskIdZero = identity("ods3b");
        OdsMeituanOrderRow nullRow = rowWithAllNullableNull(taskIdNull, "attempt-ods-3a", "ORDER-E506-NULL-001");
        OdsMeituanOrderRow zeroRow = rowWithAllNullableZero(taskIdZero, "attempt-ods-3b", "ORDER-E506-ZERO-001");

        // NULL 行：金额分列为 null。
        withDoris(taskIdNull, session -> {
            session.writer().write(nullRow);
            Map<String, Object> projected = session.reader().read(
                    plan(member(nullRow)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()).rows().getFirst();
            assertThat(projected).containsEntry("field.online-payment-cent", null);
            assertThat(projected).containsEntry("field.total-amount-yuan", new BigDecimal("17.25"));
        });

        // 0 行：同一列是 0，与上面的 NULL 明确不同。
        withDoris(taskIdZero, session -> {
            session.writer().write(zeroRow);
            Map<String, Object> projected = session.reader().read(
                    plan(member(zeroRow)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()).rows().getFirst();
            assertThat(projected).containsEntry("field.online-payment-cent", 0L);
            assertThat(projected).containsEntry("field.total-amount-yuan", new BigDecimal("0.00"));
        });
    }

    // ------------------------------------------------------------------ 3. 字段映射与类型

    @Test
    void mapsDecimalAndIntegerColumnsToTheirDeclaredTypesWithoutShifting() {
        String taskId = identity("ods4");
        OdsMeituanOrderRow row = rowWithAllNullablePresent(taskId, "attempt-ods-4", "ORDER-E506-MAP-001");

        withDoris(taskId, session -> {
            session.writer().write(row);
            Map<String, Object> projected = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()).rows().getFirst();

            // DECIMAL(18,2) → BigDecimal，INT → Integer，BIGINT → Long，VARCHAR → String。
            assertThat(projected).containsEntry("field.total-amount-yuan", new BigDecimal("123.45"));
            assertThat(projected).containsEntry("field.original-amount-yuan", new BigDecimal("150.00"));
            assertThat(projected).containsEntry("field.shipping-fee-yuan", new BigDecimal("5.50"));
            assertThat(projected).containsEntry("field.item-count", 5);
            assertThat(projected).containsEntry("field.online-payment-cent", 12345L);
            assertThat(projected).containsEntry("field.raw-status", "4");
            assertThat(projected).containsEntry("field.poi-code", "2000001");
            // 投影键顺序必须与计划一致，字段不得重排。
            assertThat(projected.keySet()).containsExactlyElementsOf(PROJECTION_COLUMNS);
        });
    }

    // ------------------------------------------------------------------ 4. 物理定位

    @Test
    void locatesExactlyTheWrittenRowByFullClaimIdentity() {
        String taskId = identity("ods5");
        OdsMeituanOrderRow row = rowWithAllNullablePresent(taskId, "attempt-ods-5", "ORDER-E506-LOC-001");

        withDoris(taskId, session -> {
            session.writer().write(row);

            assertThat(locator(row)).isEqualTo(
                    "doris://data_platform_poc/" + OdsMeituanOrderRow.TABLE + "/" + taskId
                            + "/attempt-ods-5/" + FENCING_TOKEN + "/" + CLAIM_GENERATION);

            // 同一 task/attempt 但 fencing_token 不同：必须定位失败，证明靠完整四元组。
            OdsMeituanOrderRow otherClaim = new OdsMeituanOrderRow(
                    row.taskId(), row.attemptId(), FENCING_TOKEN + 1, row.claimGeneration(),
                    row.callbackType(), row.orderId(), row.sourceAppId(), row.poiCode(), row.poiName(),
                    row.rawStatus(), row.rawPayType(),
                    row.totalAmountYuan(), row.originalAmountYuan(), row.shippingFeeYuan(),
                    row.onlinePaymentCent(), row.poiReceiveCent(), row.logisticsFeeCent(),
                    row.platformServiceFeeCent(), row.itemCount(), row.orderCreatedAt(),
                    row.sourceEventAt(), row.sourceUpdatedAt(), row.inputRef(), row.inputVersion(),
                    row.inputContentType(), row.rawPayloadSha256());

            assertThatThrownBy(() -> session.reader().read(
                    plan(member(otherClaim)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ODS_MEITUAN_ORDER_NOT_FOUND");
        });
    }

    // ------------------------------------------------------------------ 5. 异常处理

    @Test
    void rejectsManifestEvidenceThatDoesNotMatchTheRealRow() {
        String taskId = identity("ods6");
        OdsMeituanOrderRow row = rowWithAllNullablePresent(taskId, "attempt-ods-6", "ORDER-E506-EVD-001");

        withDoris(taskId, session -> {
            session.writer().write(row);

            // 摘要被篡改：必须在返回任何行之前失败，不得伪造成功。
            QueryPlanner.PhysicalMember tampered = new QueryPlanner.PhysicalMember(
                    OdsMeituanOrderRow.TABLE, "OBJECT", locator(row),
                    "sha256:" + row.contentDigest(), OdsMeituanOrderRow.schemaDigest(), "0".repeat(64),
                    1L, (long) row.canonicalBytes().length,
                    "DORIS", OdsMeituanOrderRow.STORAGE_PROFILE_ID);

            assertThatThrownBy(() -> session.reader().read(
                    plan(tampered), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ODS_MEITUAN_ORDER_CONTENT_DIGEST_MISMATCH");
        });
    }

    @Test
    void rejectsAMissingPhysicalRowWithAnExplicitError() {
        String taskId = identity("ods7");
        OdsMeituanOrderRow row = rowWithAllNullablePresent(taskId, "attempt-ods-7", "ORDER-E506-ABS-001");

        // 不写入任何行，直接读：必须显式失败，不能返回 0 行成功。
        withDoris(taskId, session -> assertThatThrownBy(() -> session.reader().read(
                plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_ODS_MEITUAN_ORDER_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ 环境与清理

    private static void withDoris(String taskId, Consumer<Session> assertions) {
        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + System.getenv("DORIS_JDBC_URL"),
                        "platform.doris.datasource.username=" + System.getenv("DORIS_USERNAME"),
                        "platform.doris.datasource.password="
                                + System.getenv().getOrDefault("DORIS_PASSWORD", ""),
                        "platform.doris.datasource.connection-timeout=" + CONNECTION_TIMEOUT.toMillis(),
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/data_service_marker",
                        "spring.datasource.username=data_service_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500",
                        "spring.flyway.enabled=false")
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        throw new IllegalStateException("Doris 上下文启动失败", context.getStartupFailure());
                    }
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
                    try {
                        assertThat((DataSource) doris).isNotSameAs(mysql);
                        assertThat(doris.getJdbcUrl()).endsWith("/data_platform_poc");
                        assertThat(rowCount(doris, taskId)).as("测试身份必须事先不存在").isZero();
                        assertions.accept(new Session(
                                doris,
                                new DorisMeituanOrderWriter(doris),
                                new DorisMeituanOrderPhysicalReader(doris, CONNECTION_TIMEOUT)));
                    } finally {
                        try {
                            deleteOwnRows(doris, taskId);
                        } finally {
                            doris.close();
                            mysql.close();
                        }
                    }
                });
    }

    private record Session(
            DataSource doris,
            DorisMeituanOrderWriter writer,
            DorisMeituanOrderPhysicalReader reader
    ) { }

    private static void deleteOwnRows(DataSource doris, String taskId) {
        new JdbcTemplate(doris).update(
                "DELETE FROM data_platform_poc.ods_meituan_order WHERE task_id = ?", taskId);
        assertThat(rowCount(doris, taskId)).as("清理后不得残留自建行").isZero();
    }

    private static long rowCount(DataSource doris, String taskId) {
        Long count = new JdbcTemplate(doris).queryForObject(
                "SELECT COUNT(*) FROM data_platform_poc.ods_meituan_order WHERE task_id = ?",
                Long.class, taskId);
        return count == null ? 0L : count;
    }

    // ------------------------------------------------------------------ 计划与证据构造

    /** 投影列固定，同时用于断言顺序。 */
    private static final List<String> PROJECTION_COLUMNS = List.of(
            "field.order-id", "field.poi-name", "field.total-amount-yuan",
            "field.original-amount-yuan", "field.shipping-fee-yuan",
            "field.online-payment-cent", "field.poi-receive-cent",
            "field.logistics-fee-cent", "field.platform-service-fee-cent",
            "field.item-count", "field.raw-status", "field.poi-code",
            "field.source-updated-at");

    private static final List<QueryPlanner.FieldBinding> PROJECTIONS = List.of(
            new QueryPlanner.FieldBinding("field.order-id", "order_id"),
            new QueryPlanner.FieldBinding("field.poi-name", "poi_name"),
            new QueryPlanner.FieldBinding("field.total-amount-yuan", "total_amount_yuan"),
            new QueryPlanner.FieldBinding("field.original-amount-yuan", "original_amount_yuan"),
            new QueryPlanner.FieldBinding("field.shipping-fee-yuan", "shipping_fee_yuan"),
            new QueryPlanner.FieldBinding("field.online-payment-cent", "online_payment_cent"),
            new QueryPlanner.FieldBinding("field.poi-receive-cent", "poi_receive_cent"),
            new QueryPlanner.FieldBinding("field.logistics-fee-cent", "logistics_fee_cent"),
            new QueryPlanner.FieldBinding("field.platform-service-fee-cent", "platform_service_fee_cent"),
            new QueryPlanner.FieldBinding("field.item-count", "item_count"),
            new QueryPlanner.FieldBinding("field.raw-status", "raw_status"),
            new QueryPlanner.FieldBinding("field.poi-code", "poi_code"),
            new QueryPlanner.FieldBinding("field.source-updated-at", "source_updated_at"));

    private static Map<String, Object> projection(OdsMeituanOrderRow row) {
        // 与 DorisMeituanOrderPhysicalReader 的投影口径一致：金额为 BigDecimal，其余保持原类型。
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("field.order-id", row.orderId());
        values.put("field.poi-name", row.poiName());
        values.put("field.total-amount-yuan", new BigDecimal(row.totalAmountYuan()));
        values.put("field.original-amount-yuan", new BigDecimal(row.originalAmountYuan()));
        values.put("field.shipping-fee-yuan", new BigDecimal(row.shippingFeeYuan()));
        values.put("field.online-payment-cent", row.onlinePaymentCent());
        values.put("field.poi-receive-cent", row.poiReceiveCent());
        values.put("field.logistics-fee-cent", row.logisticsFeeCent());
        values.put("field.platform-service-fee-cent", row.platformServiceFeeCent());
        values.put("field.item-count", row.itemCount());
        values.put("field.raw-status", row.rawStatus());
        values.put("field.poi-code", row.poiCode());
        values.put("field.source-updated-at", row.sourceUpdatedAt());
        return values;
    }

    /** 六个契约允许为 NULL 的列全部为 null；三个金额元列与计数字段给出真实值。 */
    private static OdsMeituanOrderRow rowWithAllNullableNull(String taskId, String attemptId, String orderId) {
        return new OdsMeituanOrderRow(
                taskId, attemptId, FENCING_TOKEN, CLAIM_GENERATION,
                "441", orderId, "10001", "2000001", null,
                "2", "2", "17.25", "33.45", "3.70",
                null, null, null, null, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", null,
                "ingestion-record/e506-ods-null/raw-payload", "v1", "application/json", RAW_PAYLOAD_DIGEST);
    }

    /** 同一行形状，但所有可空列都带值：用来证明 NULL 与「有值」确实被区分。 */
    private static OdsMeituanOrderRow rowWithAllNullablePresent(String taskId, String attemptId, String orderId) {
        return new OdsMeituanOrderRow(
                taskId, attemptId, FENCING_TOKEN, CLAIM_GENERATION,
                "441", orderId, "10001", "2000001", "示例门店",
                "4", "2", "123.45", "150.00", "5.50",
                12345L, 9000L, 550L, 456L, 5,
                "2026-12-23T03:26:21Z", "2026-12-23T03:28:21Z", "2026-12-23T03:28:21Z",
                "ingestion-record/e506-ods-present/raw-payload", "v1", "application/json", RAW_PAYLOAD_DIGEST);
    }

    /** 可空列中的数值列全部为 0：与 NULL 行对照，证明「0 不等于 NULL」。
     *  文本可空列按契约只能取 NULL 或非空值（空串被 {@code OdsMeituanOrderRow} 拒绝），
     *  因此这里保持 NULL，只让数值列取 0。 */
    private static OdsMeituanOrderRow rowWithAllNullableZero(String taskId, String attemptId, String orderId) {
        return new OdsMeituanOrderRow(
                taskId, attemptId, FENCING_TOKEN, CLAIM_GENERATION,
                "441", orderId, "10001", "2000001", null,
                "4", "2", "0.00", "0.00", "0.00",
                0L, 0L, 0L, 0L, 0,
                "2026-12-23T03:26:21Z", "2026-12-23T03:28:21Z", null,
                "ingestion-record/e506-ods-zero/raw-payload", "v1", "application/json", RAW_PAYLOAD_DIGEST);
    }

    private static String identity(String prefix) {
        return "e506" + prefix + RUN_SUFFIX;
    }

    private static String locator(OdsMeituanOrderRow row) {
        return "doris://data_platform_poc/" + OdsMeituanOrderRow.TABLE + "/" + row.taskId()
                + "/" + row.attemptId() + "/" + row.fencingToken() + "/" + row.claimGeneration();
    }

    private static QueryPlanner.PhysicalMember member(OdsMeituanOrderRow row) {
        return new QueryPlanner.PhysicalMember(
                OdsMeituanOrderRow.TABLE, "OBJECT", locator(row),
                "sha256:" + row.contentDigest(), OdsMeituanOrderRow.schemaDigest(), row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsMeituanOrderRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                OdsMeituanOrderReadModel.QUERY_ID, OdsMeituanOrderReadModel.QUERY_VERSION,
                OdsMeituanOrderReadModel.DATASET_ID,
                "version-e506-ods-" + RUN_SUFFIX, "publication-e506-ods-" + RUN_SUFFIX,
                1, "manifest-e506-ods-" + RUN_SUFFIX, "a".repeat(64), "2",
                OdsMeituanOrderReadModel.datasetReadContract().identity(),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsMeituanOrderRow.LOGICAL_OBJECT_ID, OdsMeituanOrderRow.TABLE,
                List.of(member), PROJECTIONS, List.of(), List.of(), Map.of(), 1, 10);
    }

    private static void requirePocDatabase(String jdbcUrl) {
        int path = jdbcUrl.indexOf('/', jdbcUrl.indexOf("://") + 3);
        if (!jdbcUrl.startsWith("jdbc:mysql:") || path < 0 || jdbcUrl.indexOf('@') >= 0) {
            throw new IllegalStateException("Doris ODS 读写闭环集成测试目标不合法，已停止且未连接");
        }
        int query = jdbcUrl.indexOf('?', path);
        String database = jdbcUrl.substring(path + 1, query < 0 ? jdbcUrl.length() : query);
        if (!"data_platform_poc".equals(database)) {
            throw new IllegalStateException("Doris ODS 读写闭环集成测试只允许 data_platform_poc，已停止且未连接");
        }
    }
}
