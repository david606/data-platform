package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Doris Writer → Reader 闭环集成测试（E5-06）。
 *
 * <p><b>验证对象是两个真实实现，不是 Mock</b>：</p>
 * <ol>
 *   <li>Writer：{@code worker-runtime} 的 {@link DorisWorkerOutputWriter}，真实 {@code INSERT}；</li>
 *   <li>Reader：{@code data-service} 的 {@link DorisPhysicalReader}，真实 {@code SELECT} + Manifest 证据核验。</li>
 * </ol>
 *
 * <p><b>与既有测试的分工</b>：{@code DorisWorkerOutputWriterTest} 与
 * {@code DorisPhysicalReaderTest} 是 Mock JDBC 单元测试；{@code DorisPhysicalReaderV2IntegrationTest}
 * 只读、且依赖 {@code DorisWorkerOutputWriterAdapterIntegrationTest} 预先写入的固定身份。
 * 本类<b>自写自读</b>：每次运行生成新的 Claim 身份，写入后立即读回，结束后删除自己创建的行，
 * 因此不依赖任何其它测试的执行顺序，也不依赖已有业务数据。</p>
 *
 * <p><b>隔离边界</b>：目标库必须恰好是 {@code data_platform_poc}（复用生产校验器
 * {@code DorisJdbcUrls.requirePocDatabase} 的同等规则），表固定为 {@code poc_events}；
 * 所有行以本次运行专属的 {@code task_id} 为前缀，清理只按该 {@code task_id} 删除。
 * 不建表、不改表、不执行 DDL，不触碰其它表与其它任务的行。</p>
 *
 * <p><b>为什么 Writer 来自 worker-runtime</b>：闭环必须调用真实写入实现。本模块的 pom 以
 * {@code classes} classifier 的 {@code test} 作用域依赖引入它，沿用 {@code ingestion} 的既有做法；
 * 该依赖不进入运行时产物。</p>
 *
 * <p>未设置 {@code DORIS_IT_ENABLED=true} 时整类跳过，不创建任何 Doris 连接。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisWriterReaderRoundTripIntegrationTest {

    /** 与生产一致的连接预算；Reader 要求剩余 Deadline 大于该值加 1 秒才发起 SQL。 */
    private static final Duration CONNECTION_TIMEOUT = Duration.ofMillis(5000);
    private static final Duration READ_DEADLINE = Duration.ofSeconds(20);

    /** poc_events 的固定表名，同时是 locator 的第一个路径段。 */
    private static final String TABLE = "poc_events";
    private static final String V2_SCHEMA_DIGEST = PocReadModel.workerOutputSchemaDigestV2();

    /** 本次 JVM 运行专属后缀：保证与历史行、其它并发运行都不冲突。 */
    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

    private static final long FENCING_TOKEN = 61L;
    private static final long CLAIM_GENERATION = 1L;

    static {
        // 校验顺序与既有门控测试一致：门控 → 必填项 → 库名；全部发生在建立连接之前。
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 读写闭环集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            requirePocDatabase(url);
        }
    }

    // ------------------------------------------------------------------ 1. 正常写入并读取

    @Test
    void writesOneRowAndReadsItBackThroughTheGovernedReader() {
        String taskId = identity("roundtrip");
        String content = "{\"rows\":[{\"order_id\":\"E5-06-RT-001\"}]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-1", FENCING_TOKEN, CLAIM_GENERATION, content);

            // Writer 侧按四段身份读回原文（Writer 自己的读回确认路径）。
            DorisWorkerOutputWriter.OutputRead writerRead = session.writer().readOutputContent(
                    taskId, "attempt-rt-1", FENCING_TOKEN, CLAIM_GENERATION);
            assertThat(writerRead.present()).isTrue();
            assertThat(writerRead.outputContent()).isEqualTo(content);

            // Reader 侧按同一 locator 走完整链路：locator 解析 → SELECT → 摘要/大小/行数核验 → 投影。
            PhysicalReadResult result = session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 1L, sha256(content))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());

            assertThat(result.totalRows()).isEqualTo(1L);
            assertThat(result.rows()).containsExactly(Map.of("field.order-id", "E5-06-RT-001"));
        });
    }

    // ------------------------------------------------------------------ 2. 多行数据

    @Test
    void readsEveryRowOfOneMultiRowPhysicalObject() {
        String taskId = identity("multirow");
        String content = "{\"rows\":["
                + "{\"order_id\":\"E5-06-MR-001\"},"
                + "{\"order_id\":\"E5-06-MR-002\"},"
                + "{\"order_id\":\"E5-06-MR-003\"}]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-2", FENCING_TOKEN, CLAIM_GENERATION, content);

            PhysicalReadResult result = session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 3L, sha256(content))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());

            // 一个物理对象内的 3 行必须全部读出，顺序保持内容顺序，不丢行也不重复。
            assertThat(result.totalRows()).isEqualTo(3L);
            assertThat(result.rows()).containsExactly(
                    Map.of("field.order-id", "E5-06-MR-001"),
                    Map.of("field.order-id", "E5-06-MR-002"),
                    Map.of("field.order-id", "E5-06-MR-003"));
        });
    }

    // ------------------------------------------------------------------ 3. 字段映射

    @Test
    void mapsEachProjectedFieldToItsOwnColumnWithoutShiftingOrDropping() {
        String taskId = identity("mapping");
        // 四个字段类型各异且互不相同，任何错位都会立刻体现在断言里。
        String content = "{\"rows\":[{\"order_id\":\"E5-06-MAP-001\","
                + "\"amount_cent\":1725,\"paid\":true,\"note\":\"中文\"}]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-3", FENCING_TOKEN, CLAIM_GENERATION, content);

            PhysicalReadResult result = session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 1L, sha256(content)),
                            List.of(
                                    new QueryPlanner.FieldBinding("field.order-id", "order_id"),
                                    new QueryPlanner.FieldBinding("field.amount-cent", "amount_cent"),
                                    new QueryPlanner.FieldBinding("field.paid", "paid"),
                                    new QueryPlanner.FieldBinding("field.note", "note"))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());

            assertThat(result.rows()).containsExactly(Map.of(
                    "field.order-id", "E5-06-MAP-001",
                    "field.amount-cent", 1725,
                    "field.paid", true,
                    "field.note", "中文"));
            // 投影顺序即计划顺序，字段不得重排。
            assertThat(result.rows().getFirst().keySet()).containsExactly(
                    "field.order-id", "field.amount-cent", "field.paid", "field.note");
        });
    }

    // ------------------------------------------------------------------ 4. NULL 值

    /**
     * {@code poc_events} 是零可空列的表（{@code output_content TEXT NOT NULL}），
     * 因此本层不存在「列值为 NULL」的情形。现有契约允许的 NULL 行为是<b>业务行内</b>的
     * {@code order_id} 必须存在且非 null：这类内容写进物理表后，Reader 必须确定性地拒绝，
     * 而不是把它当作 0 行成功返回。
     */
    @Test
    void rejectsANullBusinessKeyInsideTheRealPhysicalRow() {
        String taskId = identity("nullkey");
        String content = "{\"rows\":[{\"order_id\":null}]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-4", FENCING_TOKEN, CLAIM_GENERATION, content);

            assertThatThrownBy(() -> session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 1L, sha256(content))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("WORKER_OUTPUT_ORDER_ID_NULL");
        });
    }

    // ------------------------------------------------------------------ 5. 空结果

    @Test
    void returnsZeroRowsForAnEmptyRowsArrayInsteadOfFailingOrInventingRows() {
        String taskId = identity("emptyrows");
        String content = "{\"rows\":[]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-5", FENCING_TOKEN, CLAIM_GENERATION, content);

            PhysicalReadResult result = session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 0L, sha256(content))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext());

            assertThat(result.totalRows()).isZero();
            assertThat(result.rows()).isEmpty();
        });
    }

    @Test
    void rejectsAMissingPhysicalRowWithAnExplicitErrorInsteadOfAnEmptyResult() {
        // 不存在的身份：没有写入任何行。读取必须显式失败，不能被当作「0 行」。
        String taskId = identity("absent");

        withDoris(taskId, session -> assertThatThrownBy(() -> session.reader().read(
                plan(memberV2(locator(taskId, "attempt-rt-6", FENCING_TOKEN, CLAIM_GENERATION),
                        "{\"rows\":[{\"order_id\":\"E5-06-ABSENT\"}]}", 1L,
                        sha256("{\"rows\":[{\"order_id\":\"E5-06-ABSENT\"}]}"))),
                QueryExecutionDeadline.start(READ_DEADLINE),
                new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_OBJECT_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ 6. 物理定位

    @Test
    void locatesExactlyTheWrittenRowAndNotAnotherClaimOfTheSameTask() {
        String taskId = identity("locator");
        String content = "{\"rows\":[{\"order_id\":\"E5-06-LOC-001\"}]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-7", FENCING_TOKEN, CLAIM_GENERATION, content);

            // Writer 返回的 locator 必须是固定结构：库/表/四段 Claim 身份。
            assertThat(written.physicalLocator()).isEqualTo(
                    locator(taskId, "attempt-rt-7", FENCING_TOKEN, CLAIM_GENERATION));

            // 物理表里该四元组恰好一行，且字节与写入内容完全一致。
            assertThat(rawContents(session.doris(), taskId, "attempt-rt-7", FENCING_TOKEN, CLAIM_GENERATION))
                    .containsExactly(content);

            // 同一 task/attempt 但 fencing_token 不同的 locator 不得命中该行：
            // 证明定位靠完整四元组，而不是只靠 task_id 或前缀匹配。
            String otherClaim = locator(taskId, "attempt-rt-7", FENCING_TOKEN + 1, CLAIM_GENERATION);
            assertThatThrownBy(() -> session.reader().read(
                    plan(memberV2(otherClaim, content, 1L, sha256(content))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_OBJECT_NOT_FOUND");
        });
    }

    // ------------------------------------------------------------------ 7. 异常处理

    @Test
    void rejectsManifestEvidenceThatDoesNotMatchTheRealRow() {
        String taskId = identity("evidence");
        String content = "{\"rows\":[{\"order_id\":\"E5-06-EVD-001\"}]}";

        withDoris(taskId, session -> {
            DorisWorkerOutputWriter.PhysicalOutput written = session.writer().write(
                    taskId, "attempt-rt-8", FENCING_TOKEN, CLAIM_GENERATION, content);

            // 物理对象版本（sha256:...）由真实内容决定；声明错误摘要必须在返回任何行之前失败。
            assertThatThrownBy(() -> session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 1L, "0".repeat(64))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("DORIS_PHYSICAL_OBJECT_VERSION_MISMATCH");

            // 行数与真实内容不符时同样失败，不得截断或补行。
            assertThatThrownBy(() -> session.reader().read(
                    plan(memberV2(written.physicalLocator(), content, 2L, sha256(content))),
                    QueryExecutionDeadline.start(READ_DEADLINE),
                    new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("WORKER_OUTPUT_ROW_COUNT_MISMATCH");
        });
    }

    @Test
    void reportsAConnectionFailureInsteadOfFakingASuccessfulRead() {
        // 指向一个不会有人监听的本地端口：连接必然失败，且不涉及任何共享 Doris 数据。
        HikariDataSource unreachable = new HikariDataSource();
        unreachable.setPoolName("doris-unreachable");
        unreachable.setJdbcUrl("jdbc:mysql://127.0.0.1:1/data_platform_poc");
        unreachable.setUsername("root");
        unreachable.setPassword("");
        unreachable.setDriverClassName("com.mysql.cj.jdbc.Driver");
        unreachable.setMaximumPoolSize(1);
        unreachable.setMinimumIdle(0);
        unreachable.setInitializationFailTimeout(-1);
        unreachable.setConnectionTimeout(250);

        try {
            DorisPhysicalReader reader = new DorisPhysicalReader(
                    unreachable, new ObjectMapper(), Duration.ofMillis(250));
            String content = "{\"rows\":[{\"order_id\":\"E5-06-DEAD\"}]}";

            // 预算必须高于 connectionTimeout + 1s，否则会先因预算不足而超时，测不到连接失败路径。
            assertThatThrownBy(() -> reader.read(
                    plan(memberV2(locator("e506dead" + RUN_SUFFIX, "attempt-rt-9",
                                    FENCING_TOKEN, CLAIM_GENERATION), content, 1L, sha256(content))),
                    QueryExecutionDeadline.start(Duration.ofSeconds(5)),
                    new QueryCancellationContext()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("DORIS_QUERY_FAILED");
        } finally {
            unreachable.close();
        }
    }

    // ------------------------------------------------------------------ 环境与清理

    /**
     * 用 Data Service 生产用的 {@link DorisDataSourceConfiguration} 装配真实连接池，
     * 在回调内构造真实的 Writer 与 Reader；回调结束后按本次 {@code task_id} 删除自建行并关闭连接池。
     */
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
                        // 元数据库只作占位，本类不访问它；禁用 Flyway 以免测试试图连接它。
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
                        // 证明读写都走 Data Service 自己的 Doris 连接池，而不是元数据库。
                        assertThat((DataSource) doris).isNotSameAs(mysql);
                        assertThat(doris.getJdbcUrl()).endsWith("/data_platform_poc");
                        // 本次身份必须事先不存在：绝不复用或覆盖历史行。
                        assertThat(rowCount(doris, taskId)).as("测试身份必须事先不存在").isZero();
                        assertions.accept(new Session(
                                doris,
                                new DorisWorkerOutputWriter(doris),
                                new DorisPhysicalReader(doris, new ObjectMapper(), CONNECTION_TIMEOUT)));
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

    /** 一次测试内可用的真实依赖。 */
    private record Session(
            DataSource doris,
            DorisWorkerOutputWriter writer,
            DorisPhysicalReader reader
    ) { }

    /** 只删除本次运行专属 {@code task_id} 的行；不按前缀、不按时间、不触碰其它身份。 */
    private static void deleteOwnRows(DataSource doris, String taskId) {
        new JdbcTemplate(doris).update(
                "DELETE FROM data_platform_poc.poc_events WHERE task_id = ?", taskId);
        assertThat(rowCount(doris, taskId)).as("清理后不得残留自建行").isZero();
    }

    private static long rowCount(DataSource doris, String taskId) {
        Long count = new JdbcTemplate(doris).queryForObject(
                "SELECT COUNT(*) FROM data_platform_poc.poc_events WHERE task_id = ?",
                Long.class, taskId);
        return count == null ? 0L : count;
    }

    private static List<String> rawContents(
            DataSource doris, String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return new JdbcTemplate(doris).queryForList("""
                SELECT output_content
                FROM data_platform_poc.poc_events
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, String.class, taskId, attemptId, fencingToken, claimGeneration);
    }

    // ------------------------------------------------------------------ 计划与证据构造

    private static String identity(String prefix) {
        return "e506" + prefix + RUN_SUFFIX;
    }

    private static String locator(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return "doris://data_platform_poc/" + TABLE + "/" + taskId + "/" + attemptId
                + "/" + fencingToken + "/" + claimGeneration;
    }

    private static QueryPlanner.PhysicalMember memberV2(
            String locator, String content, long rowCount, String digest) {
        return new QueryPlanner.PhysicalMember(
                "worker-output.json", "OBJECT", locator,
                "sha256:" + digest, V2_SCHEMA_DIGEST, digest, rowCount,
                (long) content.getBytes(StandardCharsets.UTF_8).length,
                "DORIS", "doris-poc-events-v1");
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return plan(member, List.of(new QueryPlanner.FieldBinding("field.order-id", "order_id")));
    }

    private static QueryPlanner.LogicalQueryPlan plan(
            QueryPlanner.PhysicalMember member, List<QueryPlanner.FieldBinding> projections) {
        return new QueryPlanner.LogicalQueryPlan(
                PocReadModel.QUERY_ID, PocReadModel.QUERY_VERSION_V3, PocReadModel.DATASET_ID,
                "version-e506-" + RUN_SUFFIX, "publication-e506-" + RUN_SUFFIX,
                1, "manifest-e506-" + RUN_SUFFIX, "a".repeat(64), "2",
                new DatasetReadContractIdentity(
                        PocReadModel.DATASET_ID, PocReadModel.CONTRACT_ID,
                        PocReadModel.CONTRACT_VERSION_V2, PocReadModel.SCHEMA_VERSION_V2, "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 10_000, 0, 0),
                PocReadModel.LOGICAL_OBJECT_ID, "worker-output.json", List.of(member),
                projections, List.of(), List.of(), Map.of(), 1, 10);
    }

    /** 与 Data Service 生产校验器同等规则：只接受 MySQL 协议且库名恰为 data_platform_poc。 */
    private static void requirePocDatabase(String jdbcUrl) {
        int path = jdbcUrl.indexOf('/', jdbcUrl.indexOf("://") + 3);
        if (!jdbcUrl.startsWith("jdbc:mysql:") || path < 0
                || jdbcUrl.indexOf('@') >= 0) {
            throw new IllegalStateException("Doris 读写闭环集成测试目标不合法，已停止且未连接");
        }
        int query = jdbcUrl.indexOf('?', path);
        String database = jdbcUrl.substring(path + 1, query < 0 ? jdbcUrl.length() : query);
        if (!"data_platform_poc".equals(database)) {
            throw new IllegalStateException("Doris 读写闭环集成测试只允许 data_platform_poc，已停止且未连接");
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
