package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 在隔离 data_platform_poc 上验证真实 ODS 表 Schema、Claim 行数和规范化内容摘要。
 * 仅在显式设置 DORIS_IT_ENABLED=true 时运行；写入唯一合成身份，不清理或覆盖数据。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisPhysicalOutputVerifierOdsOrderIntegrationTest {

    private static final String EXPECTED_DATABASE = "data_platform_poc";
    private static final String EXPECTED_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris ODS 验证集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            String withoutQuery = url.split("\\?", 2)[0];
            if (url.indexOf('@') >= 0 || !EXPECTED_JDBC_URL.equals(withoutQuery)) {
                throw new IllegalStateException("Doris ODS 验证集成测试目标不是 data_platform_poc，已停止且未连接");
            }
        }
    }

    @Test
    void verifiesTheRealOdsSchemaAndOnePhysicalRow() {
        String taskId = "dorisodsverify" + UUID.randomUUID().toString().replace("-", "");
        String attemptId = "attempt-verify-1";
        OdsOrderPocRow row = new OdsOrderPocRow(
                taskId, attemptId, 61, 1, "ORDER-ODS-VERIFY",
                "ingestion-record/verifier", "v1", "application/json", "c".repeat(64));

        DataSource dataSource = new DriverManagerDataSource(
                System.getenv("DORIS_JDBC_URL"),
                System.getenv("DORIS_USERNAME"),
                System.getenv().getOrDefault("DORIS_PASSWORD", ""));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo(EXPECTED_DATABASE);

        Integer existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.ods_order_poc
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Integer.class, taskId, attemptId, row.fencingToken(), row.claimGeneration());
        assertThat(existing).isZero();

        jdbc.update("""
                INSERT INTO data_platform_poc.ods_order_poc (
                    task_id, attempt_id, fencing_token, claim_generation,
                    order_id, input_ref, input_version, input_content_type, raw_payload_sha256
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.inputRef(), row.inputVersion(), row.inputContentType(),
                row.rawPayloadSha256());

        OutputManifest.Member member = new OutputManifest.Member(
                OdsOrderPocRow.TABLE,
                OdsOrderPocRow.LOGICAL_OBJECT_ID,
                OutputManifest.ObjectKind.OBJECT,
                "doris://data_platform_poc/ods_order_poc/"
                        + taskId + "/" + attemptId + "/61/1",
                "sha256:" + row.contentDigest(),
                OdsOrderPocRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                OdsOrderPocRow.STORAGE_PROFILE_ID);
        PhysicalOutputVerifier.VerificationResult result = DorisVerifierTestFactory.create(jdbc).verify(
                new PhysicalOutputVerifier.VerificationRequest(
                        taskId, attemptId, row.fencingToken(), row.claimGeneration(),
                        "manifest-ods-verifier", "d".repeat(64), member));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedSchemaDigest()).isEqualTo(OdsOrderPocRow.schemaDigest());
    }
}
