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

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Worker Output v2 在真实 Doris 上的物理验证。
 *
 * <p>与 {@link WorkerOutputV2PhysicalVerifierTest}（Mock JDBC / 临时目录）严格区分：
 * 本类使用 Platform Management 自己的 {@code dorisDataSource} 连接真实
 * {@code data_platform_poc.poc_events}，只读取 Worker Runtime 真实写入测试留下的 v2 记录。
 * 未设置 {@code DORIS_IT_ENABLED=true} 时整个类跳过，不创建任何 Doris 连接。</p>
 *
 * <p>数据依赖：物理行由 {@code DorisWorkerOutputWriterAdapterIntegrationTest} 使用固定身份
 * {@code dorisadpconfirmv20001} 写入。本类<b>不插入、不更新、不删除</b>任何行；
 * 若该记录不存在或内容不符，测试明确失败并提示需要先执行 Worker Runtime 写入测试，
 * 不会自行伪造“验证通过”。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DorisPhysicalOutputVerifierV2IntegrationTest {

    /** 与 Worker Runtime 写入集成测试共享的固定身份，四个分量共同构成 Claim 物理幂等键。 */
    private static final String TASK_ID = "dorisadpconfirmv20001";
    private static final String ATTEMPT_ID = "attempt-adp-confirm-v2";
    private static final long FENCING_TOKEN = 41L;
    private static final long CLAIM_GENERATION = 1L;

    /** 与 {@code DorisWorkerOutputWriterAdapterIntegrationTest.CONTENT} 保持同一份 v2 内容。 */
    private static final String V2_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-confirm-v1\"}]}";
    private static final long V2_ROW_COUNT = 1L;

    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String V2_SCHEMA_DIGEST = PocReadModel.workerOutputSchemaDigestV2();

    private ApplicationContextRunner runner;
    private HikariDataSource doris;
    private HikariDataSource mysql;

    @BeforeAll
    void startRealDorisContext() {
        String jdbcUrl = envOr("DORIS_JDBC_URL", POC_JDBC_URL);
        // 只允许既有的隔离 POC 库，避免测试连接到其他 Doris 实例或 trade_warehouse。
        assertThat(jdbcUrl).startsWith("jdbc:mysql://").doesNotContain("@").endsWith("/data_platform_poc");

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
                    .as("v2 物理行应通过完整内容契约校验；若失败请先执行 Worker Runtime 写入集成测试"
                            + "（DorisWorkerOutputWriterAdapterIntegrationTest, taskId=%s）", TASK_ID)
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
            assertAbsent(verifier, TASK_ID, "attempt-v2-absent", FENCING_TOKEN, CLAIM_GENERATION);
            assertAbsent(verifier, TASK_ID, ATTEMPT_ID, 8L, CLAIM_GENERATION);
            assertAbsent(verifier, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, 2L);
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

    private static PhysicalOutputVerifier.VerificationRequest request(OutputManifest.Member member) {
        return requestFor(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, member);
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

    /** 构造与 Worker Runtime 写入时一致的 Manifest 成员；storageEngine/Profile 必须是 Doris 路由值。 */
    private static OutputManifest.Member member(
            String content,
            Long rowCount,
            String schemaDigest,
            String physicalObjectVersion
    ) {
        return memberFor(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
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
