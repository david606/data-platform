package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Worker Output v2 在真实 Doris 上的物理读取（Query v3 读取链路）。
 *
 * <p>与 {@link DorisPhysicalReaderTest}（Mock JDBC）严格区分：本类使用 Data Service 自己的
 * {@code dorisDataSource} 连接真实 {@code data_platform_poc.poc_events}，读取 Worker Runtime
 * 真实写入测试留下的 v2 记录，走 v2 Schema Digest 分派 + 共享
 * {@link WorkerOutputContentContract} 解码。</p>
 *
 * <p>数据依赖：物理行由 {@code DorisWorkerOutputWriterAdapterIntegrationTest} 使用固定身份
 * {@code dorisadpconfirmv20001} 写入。本类只读，不插入、不更新、不删除任何行；
 * 记录缺失时明确失败并提示先执行 Worker Runtime 写入测试。</p>
 *
 * <p>未设置 {@code DORIS_IT_ENABLED=true} 时整个类跳过，不创建 Doris 连接。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisPhysicalReaderV2IntegrationTest {

    /** 与 Worker Runtime 写入集成测试共享的固定 Claim 身份。 */
    private static final String TASK_ID = "dorisadpconfirmv20001";
    private static final String ATTEMPT_ID = "attempt-adp-confirm-v2";
    private static final long FENCING_TOKEN = 41L;
    private static final long CLAIM_GENERATION = 1L;

    /** 与 {@code DorisWorkerOutputWriterAdapterIntegrationTest.CONTENT} 同一份 v2 内容。 */
    private static final String V2_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-confirm-v1\"}]}";
    private static final long V2_ROW_COUNT = 1L;
    private static final String EXPECTED_ORDER_ID = "adapter-confirm-v1";

    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String V2_SCHEMA_DIGEST = PocReadModel.workerOutputSchemaDigestV2();

    @Test
    void readsTheRealV2RowThroughTheSharedContractAndProjectsOrderId() {
        withRealDorisReader(reader -> {
            // v3 查询预算 10000ms：Reader 要求 remaining > connectionTimeout(5000) + 1000ms 才发起 SQL。
            PhysicalReadResult result = reader.read(
                    plan(memberV2(V2_CONTENT, V2_ROW_COUNT)),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext());

            assertThat(result.totalRows()).as("物理行只含 1 行 v2 rows").isEqualTo(V2_ROW_COUNT);
            assertThat(result.rows()).containsExactly(Map.of("field.order-id", EXPECTED_ORDER_ID));
        });
    }

    @Test
    void decodesTheRealV2ContentWithTheSameContractUsedByWriterAndVerifier() {
        // 对同一份 v2 内容跑共享解码器，证明 Reader 没有第二套 JSON 校验器。
        byte[] bytes = V2_CONTENT.getBytes(StandardCharsets.UTF_8);
        WorkerOutputContentContract.Decoded decoded = WorkerOutputContentContract.decode(bytes);

        assertThat(decoded.rowCount()).isEqualTo(V2_ROW_COUNT);
        assertThat(decoded.contentDigest()).isEqualTo(sha256(V2_CONTENT));
        assertThat(decoded.byteSize()).isEqualTo(bytes.length);
        assertThat(decoded.rows()).singleElement()
                .extracting(row -> row.get("order_id"))
                .isEqualTo(EXPECTED_ORDER_ID);
    }

    @Test
    void rejectsRowCountDriftAgainstTheRealPhysicalRow() {
        withRealDorisReader(reader -> assertThatThrownBy(() -> reader.read(
                plan(memberV2(V2_CONTENT, 2L)),
                QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("WORKER_OUTPUT_ROW_COUNT_MISMATCH"));
    }

    @Test
    void rejectsContentDigestDriftBeforeReturningRows() {
        withRealDorisReader(reader -> assertThatThrownBy(() -> reader.read(
                plan(memberV2(V2_CONTENT, V2_ROW_COUNT, "0".repeat(64))),
                QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_PHYSICAL_OBJECT_VERSION_MISMATCH"));
    }

    @Test
    void rejectsByteSizeDriftAgainstTheRealPhysicalRow() {
        withRealDorisReader(reader -> {
            QueryPlanner.PhysicalMember member = new QueryPlanner.PhysicalMember(
                    "worker-output.json", "OBJECT", locator(),
                    "sha256:" + sha256(V2_CONTENT), V2_SCHEMA_DIGEST, sha256(V2_CONTENT), V2_ROW_COUNT,
                    // 声明一个与真实字节数不同的长度。
                    (long) V2_CONTENT.getBytes(StandardCharsets.UTF_8).length + 1,
                    "DORIS", "doris-poc-events-v1");

            assertThatThrownBy(() -> reader.read(plan(member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_BYTE_SIZE_MISMATCH");
        });
    }

    @Test
    void dispatchesOnSchemaDigestSoTheV1PathStillReadsRowsShapedContent() {
        withRealDorisReader(reader -> {
            // 同一物理行，用 v1 Schema Digest 声明：走既有 legacy 路径。
            // 该路径只要求内容恰好是 {"rows":[object...]}，因此这份 v2 形态内容仍可读——
            // 这是既有的 v1 兼容行为，必须保留，不能被 v2 改造破坏。
            QueryPlanner.PhysicalMember v1Member = new QueryPlanner.PhysicalMember(
                    "output.json", "OBJECT", locator(),
                    "sha256:" + sha256(V2_CONTENT), sha256("worker-runtime-simulation-output/v1"),
                    sha256(V2_CONTENT), V2_ROW_COUNT,
                    (long) V2_CONTENT.getBytes(StandardCharsets.UTF_8).length,
                    "DORIS", "doris-poc-events-v1");

            PhysicalReadResult legacy = reader.read(plan(v1Member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext());
            assertThat(legacy.rows()).containsExactly(Map.of("field.order-id", EXPECTED_ORDER_ID));

            // 同一行改用 v2 摘要：走 v2 严格契约路径，投影结果必须一致。
            PhysicalReadResult v2 = reader.read(plan(memberV2(V2_CONTENT, V2_ROW_COUNT)),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext());
            assertThat(v2.rows()).isEqualTo(legacy.rows());

            // 但两条路径的 rowCount 语义不同：v1 在 rowCount 漂移时用 legacy 错误码，
            // v2 用共享契约错误码，证明 v2 没有被静默降级成 v1。
            QueryPlanner.PhysicalMember v1Drift = new QueryPlanner.PhysicalMember(
                    "output.json", "OBJECT", locator(),
                    "sha256:" + sha256(V2_CONTENT), sha256("worker-runtime-simulation-output/v1"),
                    sha256(V2_CONTENT), 2L,
                    (long) V2_CONTENT.getBytes(StandardCharsets.UTF_8).length,
                    "DORIS", "doris-poc-events-v1");
            assertThatThrownBy(() -> reader.read(plan(v1Drift),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_ROW_COUNT_MISMATCH");
        });
    }

    @Test
    void rejectsAnOpaqueV1RowOnTheV2PathInsteadOfTreatingItAsEmpty() {
        withRealDorisReader(reader -> {
            // 历史 v1 不透明行（dorisadpconfirm0001）确实存在，但不是 v2 内容：
            // 必须报确定性契约错误，不能被当作 0 行成功返回。
            String opaque = "adapter-confirm-v1";
            QueryPlanner.PhysicalMember member = new QueryPlanner.PhysicalMember(
                    "worker-output.json", "OBJECT",
                    "doris://data_platform_poc/poc_events/dorisadpconfirm0001/attempt-adp-1/41/1",
                    "sha256:" + sha256(opaque), V2_SCHEMA_DIGEST, sha256(opaque), V2_ROW_COUNT,
                    (long) opaque.getBytes(StandardCharsets.UTF_8).length,
                    "DORIS", "doris-poc-events-v1");

            assertThatThrownBy(() -> reader.read(plan(member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("WORKER_OUTPUT_JSON_INVALID");
        });
    }

    @Test
    void rejectsAMissingPhysicalRowWithAnExplicitError() {
        withRealDorisReader(reader -> {
            QueryPlanner.PhysicalMember member = new QueryPlanner.PhysicalMember(
                    "worker-output.json", "OBJECT",
                    "doris://data_platform_poc/poc_events/doris-v2-absent-task/" + ATTEMPT_ID
                            + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION,
                    "sha256:" + sha256(V2_CONTENT), V2_SCHEMA_DIGEST, sha256(V2_CONTENT), V2_ROW_COUNT,
                    (long) V2_CONTENT.getBytes(StandardCharsets.UTF_8).length,
                    "DORIS", "doris-poc-events-v1");

            assertThatThrownBy(() -> reader.read(plan(member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(10)),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_OBJECT_NOT_FOUND");
        });
    }

    // ---------------------------------------------------------------- helpers

    /**
     * 用 Data Service 自己的 {@link DorisDataSourceConfiguration} 装配真实 Doris 连接池，
     * 在回调内构造 Reader 并在回调结束前关闭连接池（ApplicationContextRunner 会关闭上下文）。
     */
    private static void withRealDorisReader(Consumer<DorisPhysicalReader> assertions) {
        String jdbcUrl = envOr("DORIS_JDBC_URL", POC_JDBC_URL);
        // 只允许既有隔离 POC 库，避免测试连接到其他实例或 trade_warehouse。
        assertThat(jdbcUrl).startsWith("jdbc:mysql://").doesNotContain("@").endsWith("/data_platform_poc");

        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + jdbcUrl,
                        "platform.doris.datasource.username=" + envOr("DORIS_USERNAME", "root"),
                        "platform.doris.datasource.password=" + envOr("DORIS_PASSWORD", ""),
                        // 与生产一致的 5000ms 连接预算；读取预算必须高于它才能发起 SQL。
                        "platform.doris.datasource.connection-timeout=" + envOr("DORIS_CONNECTION_TIMEOUT", "5000"),
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/data_service_marker",
                        "spring.datasource.username=data_service_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500"
                )
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        throw new IllegalStateException("Data Service Doris 上下文启动失败", context.getStartupFailure());
                    }
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
                    try {
                        // 证明走的是 Data Service 自己的 Doris 连接池，而不是元数据库。
                        assertThat((DataSource) doris).isNotSameAs(mysql);
                        assertThat(doris.getJdbcUrl()).endsWith("/data_platform_poc");
                        assertions.accept(new DorisPhysicalReader(doris, new ObjectMapper(), Duration.ofMillis(5000)));
                    } finally {
                        doris.close();
                        mysql.close();
                    }
                });
    }

    private static String locator() {
        return "doris://data_platform_poc/poc_events/" + TASK_ID + "/" + ATTEMPT_ID
                + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION;
    }

    private static QueryPlanner.PhysicalMember memberV2(String content, Long rowCount) {
        return memberV2(content, rowCount, sha256(content));
    }

    private static QueryPlanner.PhysicalMember memberV2(String content, Long rowCount, String digest) {
        return new QueryPlanner.PhysicalMember(
                "worker-output.json", "OBJECT", locator(),
                "sha256:" + digest, V2_SCHEMA_DIGEST, digest, rowCount,
                (long) content.getBytes(StandardCharsets.UTF_8).length,
                "DORIS", "doris-poc-events-v1");
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                "orders.search", "v3", "dataset.poc.orders",
                "version-v2-1", "publication-v2-1", 1, "manifest-v2-1", "a".repeat(64), "2",
                new DatasetReadContractIdentity("dataset.poc.orders", "poc.worker-output", "v2",
                        "worker-output-v2", "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 10_000, 0, 0),
                "worker-output", "worker-output.json", List.of(member),
                List.of(new QueryPlanner.FieldBinding("field.order-id", "order_id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static String envOr(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
