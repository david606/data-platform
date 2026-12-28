package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryReadModel;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanDeliveryWriter;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Doris Writer → Reader 闭环集成测试：美团配送 ODS。
 *
 * <p>未设置 {@code DORIS_IT_ENABLED=true} 时整类跳过，不创建任何 Doris 连接。
 * 每次运行使用新 {@code task_id}，结束后精确删除，不触碰其它行。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisOdsMeituanDeliveryWriterReaderRoundTripIntegrationTest {

    private static final Duration CONNECTION_TIMEOUT = Duration.ofMillis(5000);
    private static final Duration READ_DEADLINE = Duration.ofSeconds(20);
    private static final long FENCING_TOKEN = 71L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    private static final String RAW_PAYLOAD_DIGEST = "d".repeat(64);

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 配送 ODS 读写闭环集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            requirePocDatabase(url);
        }
    }

    @Test
    void writesOneRowAndReadsOriginalLogisticsStatusBack() {
        String taskId = identity("d1");
        OdsMeituanDeliveryRow row = row(taskId, "attempt-d-1", "2002");

        withDoris(taskId, session -> {
            session.writer().write(row);
            DorisMeituanDeliveryWriter.ReadResult writerRead = session.writer().read(
                    taskId, "attempt-d-1", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(writerRead.present()).isTrue();
            assertThat(writerRead.row()).isEqualTo(row);
            assertThat(writerRead.row().rawLogisticsStatus()).isEqualTo("20");

            PhysicalReadResult result = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());
            assertThat(result.totalRows()).isEqualTo(1L);
            assertThat(result.rows()).containsExactly(projection(row));
        });
    }

    @Test
    void keepsMissingLogisticsCodeAsSqlNullInsteadOfEmptyString() {
        String taskId = identity("d2");
        OdsMeituanDeliveryRow row = row(taskId, "attempt-d-2", null);

        withDoris(taskId, session -> {
            session.writer().write(row);
            Map<String, Object> raw = new JdbcTemplate(session.doris()).queryForMap("""
                    SELECT logistics_code
                    FROM data_platform_poc.ods_meituan_delivery
                    WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                    """, taskId, "attempt-d-2", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(raw.values()).containsOnlyNulls();

            Map<String, Object> projected = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()).rows().getFirst();
            assertThat(projected).containsEntry("field.logistics-code", null);
            assertThat(projected).containsEntry("field.raw-logistics-status", "20");
        });
    }

    @Test
    void locatesExactlyTheWrittenRowByFullClaimIdentity() {
        String taskId = identity("d3");
        OdsMeituanDeliveryRow row = row(taskId, "attempt-d-3", "2002");

        withDoris(taskId, session -> {
            session.writer().write(row);
            OdsMeituanDeliveryRow otherClaim = new OdsMeituanDeliveryRow(
                    row.taskId(), row.attemptId(), FENCING_TOKEN + 1, row.claimGeneration(),
                    row.callbackType(), row.orderId(), row.sourceAppId(), row.poiCode(),
                    row.rawLogisticsStatus(), row.logisticsCode(),
                    row.logisticsStatusAt(), row.sourceEventAt(),
                    row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
            assertThatThrownBy(() -> session.reader().read(
                    plan(member(otherClaim)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ODS_MEITUAN_DELIVERY_NOT_FOUND");
        });
    }

    @Test
    void rejectsManifestEvidenceThatDoesNotMatchTheRealRow() {
        String taskId = identity("d4");
        OdsMeituanDeliveryRow row = row(taskId, "attempt-d-4", "2002");

        withDoris(taskId, session -> {
            session.writer().write(row);
            QueryPlanner.PhysicalMember tampered = new QueryPlanner.PhysicalMember(
                    OdsMeituanDeliveryRow.TABLE, "OBJECT", locator(row),
                    "sha256:" + row.contentDigest(), OdsMeituanDeliveryRow.schemaDigest(), "0".repeat(64),
                    1L, (long) row.canonicalBytes().length,
                    "DORIS", OdsMeituanDeliveryRow.STORAGE_PROFILE_ID);
            assertThatThrownBy(() -> session.reader().read(
                    plan(tampered), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ODS_MEITUAN_DELIVERY_CONTENT_DIGEST_MISMATCH");
        });
    }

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
                        assertThat(doris.getJdbcUrl()).endsWith("/data_platform_poc");
                        assertThat(rowCount(doris, taskId)).as("测试身份必须事先不存在").isZero();
                        assertions.accept(new Session(
                                doris,
                                new DorisMeituanDeliveryWriter(doris),
                                new DorisMeituanDeliveryPhysicalReader(doris, CONNECTION_TIMEOUT)));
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
            DorisMeituanDeliveryWriter writer,
            DorisMeituanDeliveryPhysicalReader reader
    ) { }

    private static void deleteOwnRows(DataSource doris, String taskId) {
        new JdbcTemplate(doris).update(
                "DELETE FROM data_platform_poc.ods_meituan_delivery WHERE task_id = ?", taskId);
        assertThat(rowCount(doris, taskId)).as("清理后不得残留自建行").isZero();
    }

    private static long rowCount(DataSource doris, String taskId) {
        Long count = new JdbcTemplate(doris).queryForObject(
                "SELECT COUNT(*) FROM data_platform_poc.ods_meituan_delivery WHERE task_id = ?",
                Long.class, taskId);
        return count == null ? 0L : count;
    }

    private static final List<QueryPlanner.FieldBinding> PROJECTIONS = List.of(
            new QueryPlanner.FieldBinding("field.order-id", "order_id"),
            new QueryPlanner.FieldBinding("field.raw-logistics-status", "raw_logistics_status"),
            new QueryPlanner.FieldBinding("field.logistics-code", "logistics_code"));

    private static Map<String, Object> projection(OdsMeituanDeliveryRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("field.order-id", row.orderId());
        values.put("field.raw-logistics-status", row.rawLogisticsStatus());
        values.put("field.logistics-code", row.logisticsCode());
        return values;
    }

    private static OdsMeituanDeliveryRow row(String taskId, String attemptId, String logisticsCode) {
        return new OdsMeituanDeliveryRow(
                taskId, attemptId, FENCING_TOKEN, CLAIM_GENERATION,
                "440", "9000000000000000006", "10001", "2000005",
                "20", logisticsCode,
                "2026-12-06T06:43:30Z", "2026-12-06T06:43:30Z",
                "ingestion-record/delivery-it/raw-payload", "v1", "application/json", RAW_PAYLOAD_DIGEST);
    }

    private static String identity(String prefix) {
        return "deliv" + prefix + RUN_SUFFIX;
    }

    private static String locator(OdsMeituanDeliveryRow row) {
        return "doris://data_platform_poc/" + OdsMeituanDeliveryRow.TABLE + "/" + row.taskId()
                + "/" + row.attemptId() + "/" + row.fencingToken() + "/" + row.claimGeneration();
    }

    private static QueryPlanner.PhysicalMember member(OdsMeituanDeliveryRow row) {
        return new QueryPlanner.PhysicalMember(
                OdsMeituanDeliveryRow.TABLE, "OBJECT", locator(row),
                "sha256:" + row.contentDigest(), OdsMeituanDeliveryRow.schemaDigest(), row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsMeituanDeliveryRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                OdsMeituanDeliveryReadModel.QUERY_ID, OdsMeituanDeliveryReadModel.QUERY_VERSION,
                OdsMeituanDeliveryReadModel.DATASET_ID,
                "version-deliv-" + RUN_SUFFIX, "publication-deliv-" + RUN_SUFFIX,
                1, "manifest-deliv-" + RUN_SUFFIX, "a".repeat(64), "2",
                OdsMeituanDeliveryReadModel.datasetReadContract().identity(),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsMeituanDeliveryRow.LOGICAL_OBJECT_ID, OdsMeituanDeliveryRow.TABLE,
                List.of(member), PROJECTIONS, List.of(), List.of(), Map.of(), 1, 10);
    }

    private static void requirePocDatabase(String jdbcUrl) {
        int path = jdbcUrl.indexOf('/', jdbcUrl.indexOf("://") + 3);
        if (!jdbcUrl.startsWith("jdbc:mysql:") || path < 0 || jdbcUrl.indexOf('@') >= 0) {
            throw new IllegalStateException("Doris 配送 ODS 读写闭环集成测试目标不合法，已停止且未连接");
        }
        int query = jdbcUrl.indexOf('?', path);
        String database = jdbcUrl.substring(path + 1, query < 0 ? jdbcUrl.length() : query);
        if (!"data_platform_poc".equals(database)) {
            throw new IllegalStateException("Doris 配送 ODS 读写闭环集成测试只允许 data_platform_poc，已停止且未连接");
        }
    }
}
