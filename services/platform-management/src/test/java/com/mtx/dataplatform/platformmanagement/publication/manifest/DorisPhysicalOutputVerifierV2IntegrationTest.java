package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.platformmanagement.doris.DorisDataSourceConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Worker Output v2 在真实 Doris 上的物理验证。
 *
 * <p>与 {@link WorkerOutputV2PhysicalVerifierTest}（Mock JDBC / 临时目录）严格区分：
 * 本类使用 Platform Management 自己的 {@code dorisDataSource} 连接真实
 * {@code data_platform_poc.poc_events}。未设置 {@code DORIS_IT_ENABLED=true} 时整个类跳过，
 * 不创建任何 Doris 连接。</p>
 *
 * <p>数据准备：{@code @BeforeAll} 向 {@code poc_events} 插入本次运行专属 Claim 身份的 v2 内容，
 * 再走真实核验。不依赖其它测试预先写入，不覆盖、不删除既有 POC 行。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DorisPhysicalOutputVerifierV2IntegrationTest {

    private static final String ATTEMPT_ID = "attempt-v2-verify";
    private static final long FENCING_TOKEN = 41L;
    private static final long CLAIM_GENERATION = 1L;

    /** 与 Writer v2 契约一致的合法 rows JSON；身份由每次运行生成，内容本身可复现。 */
    private static final String V2_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-confirm-v1\"}]}";
    private static final long V2_ROW_COUNT = 1L;

    private static final String V2_SCHEMA_DIGEST = PocReadModel.workerOutputSchemaDigestV2();

    private ApplicationContextRunner runner;
    private HikariDataSource doris;
    private HikariDataSource mysql;
    private String taskId;

    @BeforeAll
    void startRealDorisContext() {
        String jdbcUrl = requiredEnv("DORIS_JDBC_URL");
        // 只允许既有的隔离 POC 库，避免测试连接到其他 Doris 实例或 trade_warehouse。
        assertThat(jdbcUrl).startsWith("jdbc:mysql://").doesNotContain("@").endsWith("/data_platform_poc");

        taskId = "dorisv2verify" + UUID.randomUUID().toString().replace("-", "");
        insertUniquePocEvent(jdbcUrl, taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, V2_CONTENT);

        runner = new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + jdbcUrl,
                        "platform.doris.datasource.username=" + envOr("DORIS_USERNAME", "root"),
                        "platform.doris.datasource.password=" + envOr("DORIS_PASSWORD", ""),
                        "platform.doris.datasource.connection-timeout=" + envOr("DORIS_CONNECTION_TIMEOUT", "5000"),
                        // 元数据库仅用于满足第二个 DataSource 的装配，本测试不读取它。
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/platform_management_marker",
                        "spring.datasource.username=platform_management_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500"
                );
    }

    @AfterAll
    void closePools() {
        if (doris != null) {
            doris.close();
        }
        if (mysql != null) {
            mysql.close();
        }
    }

    @Test
    void verifiesTheRealV2PhysicalRowWrittenByWorkerRuntime() {
        runWithVerifier(verifier -> {
            PhysicalOutputVerifier.VerificationResult result = verifier.verifyWorkerOutputV2(
                    request(member(V2_CONTENT, V2_ROW_COUNT, V2_SCHEMA_DIGEST, physicalVersion(V2_CONTENT))));

            assertThat(result.status())
                    .as("本类插入的 v2 物理行应通过完整内容契约校验，taskId=%s", taskId)
                    .isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
            assertThat(result.diagnosticCode()).isNull();
            assertThat(result.observedObjectVersion()).isEqualTo(physicalVersion(V2_CONTENT));
            assertThat(result.observedContentDigest()).isEqualTo(sha256(V2_CONTENT));
            assertThat(result.observedByteSize()).isEqualTo((long) V2_CONTENT.getBytes(StandardCharsets.UTF_8).length);
            // rowCount 来自共享契约解码出的 rows 数组长度，而不是 Manifest 回显。
            assertThat(result.observedRowCount()).isEqualTo(V2_ROW_COUNT);
            assertThat(result.observedSchemaDigest()).isEqualTo(V2_SCHEMA_DIGEST);
        });
    }

    @Test
    void reportsDeterministicMismatchWhenContentDigestDoesNotMatchThePhysicalRow() {
        runWithVerifier(verifier -> {
            // 物理内容不变，只篡改声明摘要：这是确定性不一致，必须 MISMATCH，不能降级为 INDETERMINATE。
            String wrongDigest = "0".repeat(64);
            PhysicalOutputVerifier.VerificationResult result = verifier.verifyWorkerOutputV2(
                    request(member(V2_CONTENT, V2_ROW_COUNT, V2_SCHEMA_DIGEST, "sha256:" + wrongDigest)));

            assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
            assertThat(result.diagnosticCode()).isEqualTo("PHYSICAL_OBJECT_VERSION_MISMATCH");
        });
    }

    @Test
    void reportsDeterministicMismatchWhenRowCountDriftsFromThePhysicalContent() {
        runWithVerifier(verifier -> {
            // 物理内容有 1 行，Manifest 声明 2 行：内容契约解码后行数不一致，属确定性失败。
            PhysicalOutputVerifier.VerificationResult result = verifier.verifyWorkerOutputV2(
                    request(member(V2_CONTENT, 2L, V2_SCHEMA_DIGEST, physicalVersion(V2_CONTENT))));

            assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
            assertThat(result.diagnosticCode()).isEqualTo(WorkerOutputV2Verification.ROW_COUNT_MISMATCH);
            assertThat(result.observedRowCount()).isEqualTo(V2_ROW_COUNT);
        });
    }

    @Test
    void reportsMismatchWhenManifestOmitsTheRowCountThatV2Requires() {
        runWithVerifier(verifier -> {
            PhysicalOutputVerifier.VerificationResult result = verifier.verifyWorkerOutputV2(
                    request(member(V2_CONTENT, null, V2_SCHEMA_DIGEST, physicalVersion(V2_CONTENT))));

            assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
            assertThat(result.diagnosticCode()).isEqualTo(WorkerOutputV2Verification.ROW_COUNT_REQUIRED);
        });
    }

    @Test
    void rejectsTheV1SchemaDigestOnTheV2PathInsteadOfSilentlyFallingBackToV1() {
        runWithVerifier(verifier -> {
            // 用 v1 的 Schema Digest 走 v2 入口：必须拒绝，证明 v2 没有被静默降级成 v1 校验。
            String v1SchemaDigest = sha256("worker-runtime-simulation-output/v1");
            PhysicalOutputVerifier.VerificationResult result = verifier.verifyWorkerOutputV2(
                    request(member(V2_CONTENT, V2_ROW_COUNT, v1SchemaDigest, physicalVersion(V2_CONTENT))));

            assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
            assertThat(result.diagnosticCode()).isEqualTo("SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH");
        });
    }

    @Test
    void reportsNotFoundWhenTheClaimIdentityDoesNotExist() {
        runWithVerifier(verifier -> {
            // 四段身份中只替换一个分量，其余保持一致，确认匹配按完整 Claim 身份进行。
            assertAbsent(verifier, "doris-v2-absent-task", ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
            assertAbsent(verifier, taskId, "attempt-v2-absent", FENCING_TOKEN, CLAIM_GENERATION);
            assertAbsent(verifier, taskId, ATTEMPT_ID, 8L, CLAIM_GENERATION);
            assertAbsent(verifier, taskId, ATTEMPT_ID, FENCING_TOKEN, 2L);
        });
    }

    /**
     * Doris 不可用时验证器必须返回 INDETERMINATE，而不是 NOT_FOUND 或 MISMATCH。
     * 用不可达地址构造连接池，触发真实的连接失败路径（不依赖断开真实 Doris）。
     */
    @Test
    void reportsIndeterminateWhenDorisIsUnreachable() {
        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        // 保留 POC 库名以满足配置校验，但端口指向本机未监听端口。
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=jdbc:mysql://127.0.0.1:1/data_platform_poc",
                        "platform.doris.datasource.username=root",
                        "platform.doris.datasource.password=",
                        "platform.doris.datasource.connection-timeout=1000",
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/platform_management_marker",
                        "spring.datasource.username=platform_management_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500"
                )
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        throw new IllegalStateException("不可达 Doris 上下文装配失败", context.getStartupFailure());
                    }
                    HikariDataSource unreachable = context.getBean("dorisDataSource", HikariDataSource.class);
                    HikariDataSource marker = context.getBean("dataSource", HikariDataSource.class);
                    try {
                        PhysicalOutputVerifier.VerificationResult result =
                                new DorisPhysicalOutputVerifier(unreachable).verifyWorkerOutputV2(
                                        request(member(V2_CONTENT, V2_ROW_COUNT, V2_SCHEMA_DIGEST,
                                                physicalVersion(V2_CONTENT))));
                        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.INDETERMINATE);
                        assertThat(result.diagnosticCode()).isEqualTo("DORIS_QUERY_FAILED");
                    } finally {
                        unreachable.close();
                        marker.close();
                    }
                });
    }

    // ---------------------------------------------------------------- helpers

    private void runWithVerifier(java.util.function.Consumer<DorisPhysicalOutputVerifier> assertions) {
        runner.run(context -> {
            if (context.getStartupFailure() != null) {
                throw new IllegalStateException("Platform Management Doris 上下文启动失败", context.getStartupFailure());
            }
            doris = context.getBean("dorisDataSource", HikariDataSource.class);
            mysql = context.getBean("dataSource", HikariDataSource.class);
            // 证明走的是 PM 自己的 Doris 连接池，而不是元数据库。
            assertThat((DataSource) doris).isNotSameAs(mysql);
            assertThat(doris.getJdbcUrl()).endsWith("/data_platform_poc");
            assertions.accept(new DorisPhysicalOutputVerifier(doris));
        });
    }

    private static void assertAbsent(
            DorisPhysicalOutputVerifier verifier,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        // locator 必须与请求身份一致，否则会被判定为 EXECUTION_IDENTITY_MISMATCH，
        // 那样只能证明“身份不匹配”，无法证明“物理行不存在”。
        OutputManifest.Member member = memberFor(
                taskId, attemptId, fencingToken, claimGeneration,
                V2_CONTENT, V2_ROW_COUNT, V2_SCHEMA_DIGEST, physicalVersion(V2_CONTENT));
        PhysicalOutputVerifier.VerificationResult result = verifier.verifyWorkerOutputV2(
                requestFor(taskId, attemptId, fencingToken, claimGeneration, member));
        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_OBJECT_NOT_FOUND");
    }

    private PhysicalOutputVerifier.VerificationRequest request(OutputManifest.Member member) {
        return requestFor(taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, member);
    }

    private static PhysicalOutputVerifier.VerificationRequest requestFor(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            OutputManifest.Member member
    ) {
        return new PhysicalOutputVerifier.VerificationRequest(
                taskId, attemptId, fencingToken, claimGeneration,
                "manifest-v2-integration", "a".repeat(64), member
        );
    }

    /** 构造与本次插入行一致的 Manifest 成员；storageEngine/Profile 必须是 Doris 路由值。 */
    private OutputManifest.Member member(
            String content,
            Long rowCount,
            String schemaDigest,
            String physicalObjectVersion
    ) {
        return memberFor(taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                content, rowCount, schemaDigest, physicalObjectVersion);
    }

    /** 显式指定 Claim 四段身份，用于构造“物理行不存在”的 locator。 */
    private static OutputManifest.Member memberFor(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String content,
            Long rowCount,
            String schemaDigest,
            String physicalObjectVersion
    ) {
        String locator = "doris://data_platform_poc/poc_events/" + taskId + "/" + attemptId
                + "/" + fencingToken + "/" + claimGeneration;
        return new OutputManifest.Member(
                "output.json",
                "worker-output",
                OutputManifest.ObjectKind.OBJECT,
                locator,
                physicalObjectVersion,
                schemaDigest,
                sha256(content),
                rowCount,
                (long) content.getBytes(StandardCharsets.UTF_8).length,
                "DORIS",
                "doris-poc-events-v1"
        );
    }

    private static String physicalVersion(String content) {
        return "sha256:" + sha256(content);
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Doris 集成测试缺少 " + name + "，已停止且未连接");
        }
        return value;
    }

    private static String envOr(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    /**
     * 向隔离 POC 库插入本次运行专属身份。插入前确认库名与该身份尚不存在；不删除、不更新既有行。
     */
    private static void insertUniquePocEvent(
            String jdbcUrl,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String content
    ) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                jdbcUrl, envOr("DORIS_USERNAME", "root"), envOr("DORIS_PASSWORD", ""));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("data_platform_poc");
        Integer existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.poc_events
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Integer.class, taskId, attemptId, fencingToken, claimGeneration);
        assertThat(existing).isZero();
        jdbc.update("""
                INSERT INTO data_platform_poc.poc_events (
                    task_id, attempt_id, fencing_token, claim_generation, output_content
                ) VALUES (?, ?, ?, ?, ?)
                """, taskId, attemptId, fencingToken, claimGeneration, content);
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
