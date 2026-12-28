package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealReadModel;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanMealWriter;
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
 * Doris Writer → Reader 闭环集成测试：美团出餐 ODS。
 *
 * <p>未设置 {@code DORIS_IT_ENABLED=true} 时整类跳过，不创建任何 Doris 连接。
 * 每次运行使用新 {@code task_id}，结束后精确删除，不触碰其它行。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisOdsMeituanMealWriterReaderRoundTripIntegrationTest {

    private static final Duration CONNECTION_TIMEOUT = Duration.ofMillis(5000);
    private static final Duration READ_DEADLINE = Duration.ofSeconds(20);
    private static final long FENCING_TOKEN = 81L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    private static final String RAW_PAYLOAD_DIGEST = "e".repeat(64);

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 出餐 ODS 读写闭环集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            requirePocDatabase(url);
        }
    }

    @Test
    void writesAssessmentRowAndReadsOriginalStatusesBack() {
        String taskId = identity("m1");
        OdsMeituanMealRow row = assessmentRow(taskId, "attempt-m-1", null);

        withDoris(taskId, session -> {
            session.writer().write(row);
            DorisMeituanMealWriter.ReadResult writerRead = session.writer().read(
                    taskId, "attempt-m-1", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(writerRead.present()).isTrue();
            assertThat(writerRead.row()).isEqualTo(row);
            assertThat(writerRead.row().foodDoneStatus()).isEqualTo("1");
            assertThat(writerRead.row().callbackType()).isEqualTo("855");

            PhysicalReadResult result = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());
            assertThat(result.totalRows()).isEqualTo(1L);
            assertThat(result.rows()).containsExactly(projection(row));
        });
    }

    @Test
    void keepsMissingReasonAsSqlNullInsteadOfEmptyString() {
        String taskId = identity("m2");
        OdsMeituanMealRow row = assessmentRow(taskId, "attempt-m-2", null);

        withDoris(taskId, session -> {
            session.writer().write(row);
            Map<String, Object> raw = new JdbcTemplate(session.doris()).queryForMap("""
                    SELECT not_on_time_reason_type, raw_source, wm_order_id_view
                    FROM data_platform_poc.ods_meituan_meal
                    WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                    """, taskId, "attempt-m-2", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(raw.values()).containsOnlyNulls();

            Map<String, Object> projected = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()).rows().getFirst();
            assertThat(projected).containsEntry("field.not-on-time-reason-type", null);
            assertThat(projected).containsEntry("field.food-done-status", "1");
        });
    }

    @Test
    void writesDoneRowWithoutInventingAssessmentFields() {
        String taskId = identity("m3");
        OdsMeituanMealRow row = doneRow(taskId, "attempt-m-3");

        withDoris(taskId, session -> {
            session.writer().write(row);
            DorisMeituanMealWriter.ReadResult writerRead = session.writer().read(
                    taskId, "attempt-m-3", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(writerRead.row().callbackType()).isEqualTo("969");
            assertThat(writerRead.row().rawSource()).isEqualTo("0");
            assertThat(writerRead.row().foodDoneStatus()).isNull();

            Map<String, Object> projected = session.reader().read(
                    plan(member(row)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()).rows().getFirst();
            assertThat(projected).containsEntry("field.raw-source", "0");
            assertThat(projected).containsEntry("field.food-done-status", null);
        });
    }

    @Test
    void locatesExactlyTheWrittenRowByFullClaimIdentity() {
        String taskId = identity("m4");
        OdsMeituanMealRow row = assessmentRow(taskId, "attempt-m-4", "1");

        withDoris(taskId, session -> {
            session.writer().write(row);
            OdsMeituanMealRow otherClaim = new OdsMeituanMealRow(
                    row.taskId(), row.attemptId(), FENCING_TOKEN + 1, row.claimGeneration(),
                    row.callbackType(), row.orderId(), row.sourceAppId(), row.poiCode(),
                    row.foodDoneStatus(), row.onTimeStatus(), row.notOnTimeReasonType(), row.mealUpdatedAt(),
                    row.rawSource(), row.wmOrderIdView(), row.sourceEventAt(),
                    row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
            assertThatThrownBy(() -> session.reader().read(
                    plan(member(otherClaim)), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ODS_MEITUAN_MEAL_NOT_FOUND");
        });
    }

    @Test
    void rejectsManifestEvidenceThatDoesNotMatchTheRealRow() {
        String taskId = identity("m5");
        OdsMeituanMealRow row = assessmentRow(taskId, "attempt-m-5", "1");

        withDoris(taskId, session -> {
            session.writer().write(row);
            QueryPlanner.PhysicalMember tampered = new QueryPlanner.PhysicalMember(
                    OdsMeituanMealRow.TABLE, "OBJECT", locator(row),
                    "sha256:" + row.contentDigest(), OdsMeituanMealRow.schemaDigest(), "0".repeat(64),
                    1L, (long) row.canonicalBytes().length,
                    "DORIS", OdsMeituanMealRow.STORAGE_PROFILE_ID);
            assertThatThrownBy(() -> session.reader().read(
                    plan(tampered), QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ODS_MEITUAN_MEAL_CONTENT_DIGEST_MISMATCH");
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
                                new DorisMeituanMealWriter(doris),
                                new DorisMeituanMealPhysicalReader(doris, CONNECTION_TIMEOUT)));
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
            DorisMeituanMealWriter writer,
            DorisMeituanMealPhysicalReader reader
    ) { }

    private static void deleteOwnRows(DataSource doris, String taskId) {
        new JdbcTemplate(doris).update(
                "DELETE FROM data_platform_poc.ods_meituan_meal WHERE task_id = ?", taskId);
        assertThat(rowCount(doris, taskId)).as("清理后不得残留自建行").isZero();
    }

    private static long rowCount(DataSource doris, String taskId) {
        Long count = new JdbcTemplate(doris).queryForObject(
                "SELECT COUNT(*) FROM data_platform_poc.ods_meituan_meal WHERE task_id = ?",
                Long.class, taskId);
        return count == null ? 0L : count;
    }

    private static final List<QueryPlanner.FieldBinding> PROJECTIONS = List.of(
            new QueryPlanner.FieldBinding("field.order-id", "order_id"),
            new QueryPlanner.FieldBinding("field.callback-type", "callback_type"),
            new QueryPlanner.FieldBinding("field.food-done-status", "food_done_status"),
            new QueryPlanner.FieldBinding("field.not-on-time-reason-type", "not_on_time_reason_type"),
            new QueryPlanner.FieldBinding("field.raw-source", "raw_source"));

    private static Map<String, Object> projection(OdsMeituanMealRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("field.order-id", row.orderId());
        values.put("field.callback-type", row.callbackType());
        values.put("field.food-done-status", row.foodDoneStatus());
        values.put("field.not-on-time-reason-type", row.notOnTimeReasonType());
        values.put("field.raw-source", row.rawSource());
        return values;
    }

    private static OdsMeituanMealRow assessmentRow(String taskId, String attemptId, String reason) {
        return new OdsMeituanMealRow(
                taskId, attemptId, FENCING_TOKEN, CLAIM_GENERATION,
                "855", "9000000000000000007", "10001", "2000007",
                "1", "2", reason, "2026-12-06T06:43:31Z",
                null, null, "2026-12-06T06:43:32Z",
                "ingestion-record/meal-it/raw-payload", "v1", "application/json", RAW_PAYLOAD_DIGEST);
    }

    private static OdsMeituanMealRow doneRow(String taskId, String attemptId) {
        return new OdsMeituanMealRow(
                taskId, attemptId, FENCING_TOKEN, CLAIM_GENERATION,
                "969", "9000000000000011", "10001", "2000009",
                null, null, null, null,
                "0", "900000000000000009", "2026-12-06T06:43:28Z",
                "ingestion-record/meal-it/raw-payload", "v1", "application/json", RAW_PAYLOAD_DIGEST);
    }

    private static String identity(String prefix) {
        return "meal" + prefix + RUN_SUFFIX;
    }

    private static String locator(OdsMeituanMealRow row) {
        return "doris://data_platform_poc/" + OdsMeituanMealRow.TABLE + "/" + row.taskId()
                + "/" + row.attemptId() + "/" + row.fencingToken() + "/" + row.claimGeneration();
    }

    private static QueryPlanner.PhysicalMember member(OdsMeituanMealRow row) {
        return new QueryPlanner.PhysicalMember(
                OdsMeituanMealRow.TABLE, "OBJECT", locator(row),
                "sha256:" + row.contentDigest(), OdsMeituanMealRow.schemaDigest(), row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsMeituanMealRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                OdsMeituanMealReadModel.QUERY_ID, OdsMeituanMealReadModel.QUERY_VERSION,
                OdsMeituanMealReadModel.DATASET_ID,
                "version-meal-" + RUN_SUFFIX, "publication-meal-" + RUN_SUFFIX,
                1, "manifest-meal-" + RUN_SUFFIX, "a".repeat(64), "2",
                OdsMeituanMealReadModel.datasetReadContract().identity(),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsMeituanMealRow.LOGICAL_OBJECT_ID, OdsMeituanMealRow.TABLE,
                List.of(member), PROJECTIONS, List.of(), List.of(), Map.of(), 1, 10);
    }

    private static void requirePocDatabase(String jdbcUrl) {
        int path = jdbcUrl.indexOf('/', jdbcUrl.indexOf("://") + 3);
        if (!jdbcUrl.startsWith("jdbc:mysql:") || path < 0 || jdbcUrl.indexOf('@') >= 0) {
            throw new IllegalStateException("Doris 出餐 ODS 读写闭环集成测试目标不合法，已停止且未连接");
        }
        int query = jdbcUrl.indexOf('?', path);
        String database = jdbcUrl.substring(path + 1, query < 0 ? jdbcUrl.length() : query);
        if (!"data_platform_poc".equals(database)) {
            throw new IllegalStateException("Doris 出餐 ODS 读写闭环集成测试只允许 data_platform_poc，已停止且未连接");
        }
    }
}
