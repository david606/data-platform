package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 Claim 领取后，经 ClaimAware 使用 Spring 选出的 Doris Adapter 完成登记、物理写入、Manifest 和结果提交。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过，不创建 Doris 连接。
 * 本次运行生成的测试身份必须事先不存在。本测试不删除、不覆盖已有数据。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.datasource.url=${WORKER_RUNTIME_CLAIM_AWARE_IT_DB_URL:jdbc:mysql://127.0.0.1:3306/worker_runtime_claim_aware_it_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8}",
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false",
        "platform.doris.enabled=true",
        "platform.doris.datasource.url=${DORIS_JDBC_URL}",
        "platform.doris.datasource.username=${DORIS_USERNAME}",
        "platform.doris.datasource.password=${DORIS_PASSWORD:}",
        "platform.doris.datasource.connection-timeout=${DORIS_CONNECTION_TIMEOUT:5000}",
        "worker-runtime.output.root=${java.io.tmpdir}/data-platform-doris-claimaware-success-it"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClaimAwareDorisAdapterSuccessIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(ClaimAwareDorisAdapterSuccessIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_claim_aware_it_db";
    private static final String DORIS_DATABASE = "data_platform_poc";
    private static final String TASK_ID = DorisIntegrationTestIdentity.task("dorisadpclaimok0001");
    private static final String ATTEMPT_ID = DorisIntegrationTestIdentity.attempt("attempt-adp-claim-ok");
    private static final long FENCING_TOKEN = 91;
    private static final long CLAIM_GENERATION = 1;
    private static final String CONTENT = "{\"rows\":[{\"order_id\":\"adapter-claim-success-v1\"}]}";
    private static final String RUNNER_ID = "runner-doris-claim-ok";
    private static final String LOCATOR =
            "doris://data_platform_poc/poc_events/" + TASK_ID + "/" + ATTEMPT_ID + "/91/1";
    private static final String MANIFEST_REF =
            "localmanifest://" + TASK_ID + "/" + ATTEMPT_ID + "/91/1/manifest.json";

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            String withoutQuery = url.split("\\?", 2)[0];
            if (url.indexOf('@') >= 0 || !POC_JDBC_URL.equals(withoutQuery)) {
                throw new IllegalStateException("Doris 连接目标不是既有 POC，已停止且未连接");
            }
        }
    }

    @Autowired
    private DataSource mysql;
    @Autowired
    @Qualifier("dorisDataSource")
    private DataSource doris;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ClaimAwareExecutionResultService results;
    @Autowired
    private WorkerExecutionClaimRepository claims;
    @Autowired
    private ObjectMapper mapper;
    @Value("${worker-runtime.output.root}")
    private String outputRoot;

    @BeforeAll
    void confirmDatabases() throws Exception {
        assertThat(jdbcUrl(mysql)).contains("/" + MYSQL_DATABASE);
        assertThat(jdbcUrl(doris)).doesNotContain("@").startsWith(POC_JDBC_URL);
        assertThat(mysql).isNotSameAs(doris);
        assertThat(currentDatabase(mysql)).isEqualTo(MYSQL_DATABASE);
        assertThat(currentDatabase(doris)).isEqualTo(DORIS_DATABASE);
    }

    @Test
    void claimAwarePersistsDorisOutputRegistrationManifestAndResult() throws Exception {
        refuseIfIdentityAlreadyExists();
        refuseIfAnotherWorkItemWouldBeClaimed();
        WorkerExecutionClaimRepository.Claim claim = claimNewWork();
        assertThat(claim.taskId()).isEqualTo(TASK_ID);
        assertThat(claim.attemptId()).isEqualTo(ATTEMPT_ID);
        assertThat(claim.fencingToken()).isEqualTo(FENCING_TOKEN);
        assertThat(claim.claimGeneration()).isEqualTo(CLAIM_GENERATION);

        ExecutionResultService.Submission submission = results.submit(claim, new ExecutionResultRequest(
                FENCING_TOKEN, "SUCCEEDED", CONTENT, null, null, "correlation-doris-claim-ok", "cause-doris-claim-ok"));

        String contentDigest = LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8));
        int byteSize = CONTENT.getBytes(StandardCharsets.UTF_8).length;
        String resultDigest = LocalWorkerOutputWriter.workerResultDigest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest);
        assertRegistration(contentDigest, byteSize);
        assertDorisRow();
        byte[] manifestBytes = assertManifest(contentDigest, byteSize);
        assertThat(submission.disposition()).isEqualTo("CREATED");
        assertThat(submission.outcome()).isEqualTo("SUCCEEDED");
        assertThat(submission.outputManifestRef()).isEqualTo(MANIFEST_REF);
        assertThat(submission.resultDigest()).isEqualTo(resultDigest);
        assertThat(submission.manifestDigest()).isEqualTo(LocalWorkerOutputWriter.sha256Hex(manifestBytes));
        assertResultAndOutbox(submission.eventId(), resultDigest);
        assertThat(workStatus()).isEqualTo("RESULT_REPORTED");
        assertThat(claimToken()).isNull();
        assertThat(leaseUntil()).isNull();
        log.info(
                "ClaimAware Doris 成功路径已确认，taskId={}，attemptId={}，fencingToken={}，claimGeneration={}，"
                        + "contentDigest={}，byteSize={}，resultDigest={}，manifestDigest={}，workStatus=RESULT_REPORTED",
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                contentDigest, byteSize, resultDigest, submission.manifestDigest());
    }

    private void refuseIfIdentityAlreadyExists() throws Exception {
        Integer registrations = jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        if (registrations != null && registrations > 0) {
            throw new IllegalStateException("输出登记已存在，停止且不覆盖");
        }
        Integer executions = jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID);
        if (executions != null && executions > 0) {
            throw new IllegalStateException("执行登记已存在，停止且不覆盖");
        }
        if (dorisRowCount() > 0) {
            throw new IllegalStateException("Doris 物理行已存在，停止且不覆盖");
        }
        if (Files.exists(manifestFile())) {
            throw new IllegalStateException("Manifest 已存在，停止且不覆盖");
        }
    }

    private void refuseIfAnotherWorkItemWouldBeClaimed() {
        Integer eligible = jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_work_item
                WHERE (work_status = 'READY' AND available_at <= UTC_TIMESTAMP(6))
                   OR (work_status IN ('CLAIMED', 'RUNNING') AND lease_until <= UTC_TIMESTAMP(6))
                """, Integer.class);
        if (eligible != null && eligible > 0) {
            throw new IllegalStateException("存在其他可领取工作，停止以免领取无关 Claim");
        }
    }

    private WorkerExecutionClaimRepository.Claim claimNewWork() {
        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, ?, 'claim-doris-pipeline', 'v1',
                        JSON_OBJECT(), 'REGISTERED', UTC_TIMESTAMP(6))
                """, TASK_ID, ATTEMPT_ID, UUID.randomUUID().toString(), FENCING_TOKEN);
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, TASK_ID, ATTEMPT_ID);
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', TIMESTAMP('1970-01-01 00:00:00'), 0,
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, TASK_ID, ATTEMPT_ID, registrationId);
        WorkerExecutionClaimRepository.Claim claim = claims.claimNext(RUNNER_ID, Duration.ofHours(6));
        if (claim == null || !TASK_ID.equals(claim.taskId())) {
            throw new IllegalStateException("领取到的 Claim 不是本次新工作，停止且不继续提交");
        }
        claims.markRunning(claim);
        return claim;
    }

    private void assertRegistration(String contentDigest, int byteSize) {
        List<RegistrationRow> rows = jdbc.query("""
                SELECT content_sha256, content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> new RegistrationRow(
                        rs.getString("content_sha256"), rs.getLong("content_size_bytes")),
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        assertThat(rows).containsExactly(new RegistrationRow(contentDigest, byteSize));
    }

    private void assertDorisRow() {
        List<String> contents = new JdbcTemplate(doris).query("""
                SELECT output_content
                FROM data_platform_poc.poc_events
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> rs.getString("output_content"),
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        assertThat(contents).containsExactly(CONTENT);
    }

    private byte[] assertManifest(String contentDigest, int byteSize) throws Exception {
        Path manifestFile = manifestFile();
        assertThat(Files.isRegularFile(manifestFile)).isTrue();
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        JsonNode manifest = mapper.readTree(manifestBytes);
        assertThat(manifest.get("manifestVersion").asText()).isEqualTo("2");
        assertThat(manifest.get("taskId").asText()).isEqualTo(TASK_ID);
        assertThat(manifest.get("attemptId").asText()).isEqualTo(ATTEMPT_ID);
        assertThat(manifest.get("fencingToken").asLong()).isEqualTo(FENCING_TOKEN);
        assertThat(manifest.get("claimGeneration").asLong()).isEqualTo(CLAIM_GENERATION);
        JsonNode member = manifest.get("members").get(0);
        assertThat(member.get("physicalLocator").asText()).isEqualTo(LOCATOR);
        assertThat(member.get("physicalLocator").asText()).startsWith("doris://");
        assertThat(member.get("contentDigest").asText()).isEqualTo(contentDigest);
        assertThat(member.get("byteSize").asLong()).isEqualTo(byteSize);
        assertThat(member.get("schemaDigest").asText()).isEqualTo(
                com.mtx.dataplatform.contracts.poc.PocReadModel.workerOutputSchemaDigestV2());
        assertThat(member.get("rowCount").asLong()).isEqualTo(1);
        assertThat(member.get("physicalObjectVersion").asText()).isEqualTo("sha256:" + contentDigest);
        assertThat(member.get("storageEngine").asText()).isEqualTo("DORIS");
        assertThat(member.get("storageProfileId").asText()).isEqualTo("doris-poc-events-v1");
        return manifestBytes;
    }

    private void assertResultAndOutbox(String eventId, String resultDigest) throws Exception {
        List<ResultRow> results = jdbc.query("""
                SELECT outcome, fencing_token, claim_generation, event_id
                FROM worker_execution_result
                WHERE task_id = ? AND attempt_id = ?
                """, (rs, rowNum) -> new ResultRow(
                        rs.getString("outcome"), rs.getLong("fencing_token"),
                        rs.getLong("claim_generation"), rs.getString("event_id")),
                TASK_ID, ATTEMPT_ID);
        assertThat(results).containsExactly(new ResultRow("SUCCEEDED", FENCING_TOKEN, CLAIM_GENERATION, eventId));

        List<String> payloads = jdbc.query("""
                SELECT event_type, event_payload
                FROM worker_event_outbox
                WHERE task_id = ?
                """, (rs, rowNum) -> rs.getString("event_type") + "\n" + rs.getString("event_payload"), TASK_ID);
        assertThat(payloads).hasSize(1);
        String payloadText = payloads.get(0);
        assertThat(payloadText).startsWith("task.execution.succeeded\n");
        JsonNode event = mapper.readTree(payloadText.substring(payloadText.indexOf('\n') + 1));
        assertThat(event.get("eventId").asText()).isEqualTo(eventId);
        JsonNode payload = event.get("payload");
        assertThat(payload.get("outputManifestRef").asText()).isEqualTo(MANIFEST_REF);
        assertThat(payload.get("resultDigest").asText()).isEqualTo(resultDigest);
        assertThat(payload.get("taskId").asText()).isEqualTo(TASK_ID);
        assertThat(payload.get("attemptId").asText()).isEqualTo(ATTEMPT_ID);
        assertThat(payload.get("fencingToken").asLong()).isEqualTo(FENCING_TOKEN);
        assertThat(payload.has("manifestDigest")).isFalse();
        assertThat(payload.has("claimGeneration")).isFalse();
    }

    private int dorisRowCount() {
        Integer count = new JdbcTemplate(doris).queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.poc_events
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        return count == null ? 0 : count;
    }

    private Path manifestFile() throws Exception {
        Path root = Path.of(outputRoot).toAbsolutePath().normalize();
        Path realRoot = Files.exists(root) ? root.toRealPath() : root;
        return realRoot.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN))
                .resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
    }

    private String workStatus() {
        return jdbc.queryForObject("""
                SELECT work_status FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?
                """, String.class, TASK_ID, ATTEMPT_ID);
    }

    private String claimToken() {
        return jdbc.queryForObject("""
                SELECT claim_token FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?
                """, String.class, TASK_ID, ATTEMPT_ID);
    }

    private Object leaseUntil() {
        return jdbc.queryForObject("""
                SELECT lease_until FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?
                """, (rs, rowNum) -> rs.getTimestamp("lease_until"), TASK_ID, ATTEMPT_ID);
    }

    private static String jdbcUrl(DataSource dataSource) {
        assertThat(dataSource).isInstanceOf(HikariDataSource.class);
        return ((HikariDataSource) dataSource).getJdbcUrl();
    }

    private static String currentDatabase(DataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()");
             ResultSet rows = statement.executeQuery()) {
            assertThat(rows.next()).isTrue();
            return rows.getString(1);
        }
    }

    private record RegistrationRow(String contentSha256, long contentSizeBytes) {
    }

    private record ResultRow(String outcome, long fencingToken, long claimGeneration, String eventId) {
    }
}
