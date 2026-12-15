package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.platformmanagement.doris.DorisDataSourceConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 用 Platform Management 自己的 Doris 连接池只读一条已存在的 poc_events 记录。
 * 未设置 DORIS_IT_ENABLED=true 时整个测试跳过，不创建连接，普通模块测试不会访问 Doris。
 * 不插入、不更新、不删除。查询异常仍由 DorisPhysicalOutputVerifierTest 覆盖，这里不断开 Doris。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisPhysicalOutputVerifierIntegrationTest {

    private static final String EXISTING_TASK_ID = "doriswitd189c51a0fcb44a59295e4bdf6749eaf";
    private static final String EXISTING_ATTEMPT_ID = "attempt-1";
    private static final long EXISTING_FENCING_TOKEN = 7L;
    private static final long EXISTING_CLAIM_GENERATION = 1L;
    private static final String EXISTING_CONTENT = "{\"b\": 2, \"a\": 1, \"note\": \"中文\"}";
    private static final long EXISTING_BYTE_SIZE = 34L;
    private static final String DEFAULT_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String SCHEMA_FINGERPRINT = "worker-runtime-simulation-output/v1";

    @Test
    void readsExistingRowThroughPlatformManagementDorisPool() {
        String jdbcUrl = envOr("DORIS_JDBC_URL", DEFAULT_JDBC_URL);
        assertThat(jdbcUrl).startsWith("jdbc:mysql://").doesNotContain("@").endsWith("/data_platform_poc");
        System.out.println("doris_read_target=" + jdbcUrl.substring("jdbc:mysql://".length()));

        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + jdbcUrl,
                        "platform.doris.datasource.username=" + envOr("DORIS_USERNAME", "root"),
                        "platform.doris.datasource.password=" + envOr("DORIS_PASSWORD", ""),
                        "platform.doris.datasource.connection-timeout=" + envOr("DORIS_CONNECTION_TIMEOUT", "5000"),
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/platform_management_marker",
                        "spring.datasource.username=platform_management_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500")
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        throw new IllegalStateException("Platform Management Doris 上下文启动失败", context.getStartupFailure());
                    }
                    assertThat(context).hasSingleBean(DorisDataSourceConfiguration.class);
                    HikariDataSource doris = context.getBean("dorisDataSource", HikariDataSource.class);
                    HikariDataSource mysql = context.getBean("dataSource", HikariDataSource.class);
                    assertThat(context.getBean(DataSource.class)).isSameAs(mysql).isNotSameAs(doris);
                    assertThat(doris.getPoolName()).isEqualTo("doris");
                    assertThat(doris.getJdbcUrl()).isEqualTo(jdbcUrl);
                    assertThat(mysql.getJdbcUrl()).contains("platform_management_marker");
                    try {
                        DorisPhysicalOutputVerifier verifier = new DorisPhysicalOutputVerifier(doris);
                        String digest = sha256(EXISTING_CONTENT);
                        PhysicalOutputVerifier.VerificationResult verified = verifier.verify(request(
                                EXISTING_TASK_ID, EXISTING_ATTEMPT_ID,
                                EXISTING_FENCING_TOKEN, EXISTING_CLAIM_GENERATION
                        ));

                        assertThat(verified.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
                        assertThat(verified.diagnosticCode()).isNull();
                        assertThat(EXISTING_CONTENT.getBytes(StandardCharsets.UTF_8)).hasSize(34);
                        assertThat(verified.observedContentDigest()).isEqualTo(digest);
                        assertThat(verified.observedObjectVersion()).isEqualTo("sha256:" + digest);
                        assertThat(verified.observedByteSize()).isEqualTo(EXISTING_BYTE_SIZE);
                        assertThat(verified.observedRowCount()).isNull();

                        assertAbsent(verifier, "doris-verifier-absent-task", EXISTING_ATTEMPT_ID,
                                EXISTING_FENCING_TOKEN, EXISTING_CLAIM_GENERATION);
                        assertAbsent(verifier, EXISTING_TASK_ID, "attempt-absent",
                                EXISTING_FENCING_TOKEN, EXISTING_CLAIM_GENERATION);
                        assertAbsent(verifier, EXISTING_TASK_ID, EXISTING_ATTEMPT_ID,
                                8L, EXISTING_CLAIM_GENERATION);
                        assertAbsent(verifier, EXISTING_TASK_ID, EXISTING_ATTEMPT_ID,
                                EXISTING_FENCING_TOKEN, 2L);
                    } finally {
                        doris.close();
                        mysql.close();
                    }
                });
    }

    private static void assertAbsent(
            DorisPhysicalOutputVerifier verifier,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        PhysicalOutputVerifier.VerificationResult result = verifier.verify(
                request(taskId, attemptId, fencingToken, claimGeneration)
        );
        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.NOT_FOUND);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_OBJECT_NOT_FOUND");
    }

    private static PhysicalOutputVerifier.VerificationRequest request(
            String taskId, String attemptId, long fencingToken, long claimGeneration
    ) {
        String digest = sha256(EXISTING_CONTENT);
        String locator = "doris://data_platform_poc/poc_events/"
                + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
        OutputManifest.Member member = new OutputManifest.Member(
                "output.json",
                "worker-output",
                OutputManifest.ObjectKind.OBJECT,
                locator,
                "sha256:" + digest,
                sha256(SCHEMA_FINGERPRINT),
                digest,
                null,
                EXISTING_BYTE_SIZE
        );
        return new PhysicalOutputVerifier.VerificationRequest(
                taskId, attemptId, fencingToken, claimGeneration,
                "manifest-1", "a".repeat(64), member
        );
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
