package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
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
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 登记、真实 Doris 写入和真实本地 Manifest 的适配器验证。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过，不创建 Doris 连接。
 *
 * <p>使用 v2 专用固定身份（{@code dorisadpconfirmv20001}），而不是 Worker Output v1 时代的
 * {@code dorisadpconfirm0001}：后者在 Doris 中仍是 v1 不透明内容，而本测试内容常量已升级为
 * v2 JSON rows，复用旧身份会在 {@code @BeforeAll} 因“存量内容不同”直接中止。
 * 独立身份既保留“不覆盖已有不同内容”的保护，也让 Platform Management / Data Service 的
 * 真实 Doris v2 验证可以引用同一份稳定物理记录。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false",
        "platform.doris.enabled=true",
        "platform.doris.datasource.url=${DORIS_JDBC_URL}",
        "platform.doris.datasource.username=${DORIS_USERNAME}",
        "platform.doris.datasource.password=${DORIS_PASSWORD:}",
        "platform.doris.datasource.connection-timeout=${DORIS_CONNECTION_TIMEOUT:5000}"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DorisWorkerOutputWriterAdapterIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(DorisWorkerOutputWriterAdapterIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String TASK_ID = "dorisadpconfirmv20001";
    private static final String ATTEMPT_ID = "attempt-adp-confirm-v2";
    private static final long FENCING_TOKEN = 41;
    private static final long CLAIM_GENERATION = 1;
    private static final String CONTENT = "{\"rows\":[{\"order_id\":\"adapter-confirm-v1\"}]}";
    private static final String REJECTED_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-confirm-rejected\"}]}";
    private static final String LOCATOR =
            "doris://data_platform_poc/poc_events/" + TASK_ID + "/" + ATTEMPT_ID + "/41/1";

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

    @TempDir
    static Path tempDir;

    @Autowired
    private DataSource mysql;
    @Autowired
    @Qualifier("dorisDataSource")
    private DataSource doris;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DorisWorkerOutputWriter dorisWriter;
    @Autowired
    private WorkerOutputRegistrationRepository registrations;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestFile;
    private WorkerOutputWriter.OutputArtifact firstArtifact;
    private byte[] manifestBytes;
    private Object registrationCreatedAt;

    @BeforeAll
    void confirmTargetsAndRejectConflictingIdentity() throws Exception {
        String mysqlUrl = jdbcUrl(mysql);
        String dorisUrl = jdbcUrl(doris);
        assertThat(mysqlUrl).contains("/" + MYSQL_DATABASE);
        assertThat(dorisUrl).doesNotContain("@").startsWith(POC_JDBC_URL);
        assertThat(mysql).isNotSameAs(doris);
        try (Connection connection = mysql.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()")) {
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(MYSQL_DATABASE);
            }
        }
        try (Connection connection = doris.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()")) {
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("data_platform_poc");
            }
        }
        rejectIfStoredContentDiffers();
        Path root = tempDir.toRealPath();
        adapter = new DorisWorkerOutputWriterAdapter(
                dorisWriter,
                registrations,
                new LocalWorkerManifestWriter(root, mapper));
        manifestFile = root.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN))
                .resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
        log.info("集成测试目标已确认，mysqlDatabase={}，dorisTarget=192.168.0.198:9030/data_platform_poc，taskId={}",
                MYSQL_DATABASE, TASK_ID);
    }

    @Test
    @Order(1)
    void writesAndConfirmsTheFirstPhysicalRow() throws Exception {
        firstArtifact = persist(CONTENT);

        manifestBytes = Files.readAllBytes(manifestFile);
        RegistrationRow registration = singleRegistration();
        registrationCreatedAt = registration.createdAt();
        List<String> dorisRows = readDorisContents();
        String contentDigest = LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8));

        assertThat(firstArtifact.outputManifestRef()).isEqualTo(
                "localmanifest://" + TASK_ID + "/" + ATTEMPT_ID + "/41/1/manifest.json");
        assertThat(firstArtifact.resultDigest()).isEqualTo(LocalWorkerOutputWriter.workerResultDigest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest));
        assertThat(firstArtifact.manifestDigest()).isEqualTo(
                LocalWorkerOutputWriter.sha256Hex(manifestBytes));
        assertThat(registration.sha256()).isEqualTo(contentDigest);
        assertThat(registration.byteSize()).isEqualTo(CONTENT.getBytes(StandardCharsets.UTF_8).length);
        assertThat(dorisRows).containsExactly(CONTENT);
        assertManifest(manifestBytes, contentDigest);
        assertThat(manifestFile.resolveSibling("output.json")).doesNotExist();
        log.info("测试A registrationSha256={} registrationBytes={} dorisRows={} manifestDigest={} manifest={}",
                registration.sha256(), registration.byteSize(), dorisRows.size(),
                firstArtifact.manifestDigest(), new String(manifestBytes, StandardCharsets.UTF_8));
    }

    @Test
    @Order(2)
    void repeatsTheSameContentWithoutChangingThePhysicalRowOrManifest() throws Exception {
        WorkerOutputWriter.OutputArtifact retry = persist(CONTENT);

        assertThat(retry).isEqualTo(firstArtifact);
        assertThat(Files.readAllBytes(manifestFile)).isEqualTo(manifestBytes);
        RegistrationRow registration = singleRegistration();
        assertThat(registration.createdAt()).isEqualTo(registrationCreatedAt);
        assertThat(readDorisContents()).containsExactly(CONTENT);
        log.info("测试B registrationRows=1 dorisRows=1 createdAtUnchanged=true artifactEqual=true");
    }

    @Test
    @Order(3)
    void rejectsDifferentContentWithoutChangingRegistrationDorisOrManifest() throws Exception {
        assertThat(readDorisContents()).containsExactly(CONTENT);

        assertThatThrownBy(() -> persist(REJECTED_CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class)
                .hasMessage("Doris output already exists with different content");

        RegistrationRow registration = singleRegistration();
        assertThat(registration.sha256()).isEqualTo(
                LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8)));
        assertThat(registration.createdAt()).isEqualTo(registrationCreatedAt);
        assertThat(readDorisContents()).containsExactly(CONTENT);
        assertThat(Files.readAllBytes(manifestFile)).isEqualTo(manifestBytes);
        log.info("测试C conflict=true registrationRows=1 dorisRows=1 manifestUnchanged=true");
    }

    @Test
    @Order(4)
    void manifestBytesMatchTheExistingDigestAlgorithms() throws Exception {
        byte[] fileBytes = Files.readAllBytes(manifestFile);
        String contentDigest = LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8));
        long byteSize = CONTENT.getBytes(StandardCharsets.UTF_8).length;

        assertThat(fileBytes).isEqualTo(manifestBytes);
        assertManifest(fileBytes, contentDigest);
        assertThat(firstArtifact.resultDigest()).isEqualTo(LocalWorkerOutputWriter.workerResultDigest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest));
        assertThat(firstArtifact.manifestDigest()).isEqualTo(LocalWorkerOutputWriter.sha256Hex(fileBytes));
        JsonNode member = mapper.readTree(fileBytes).path("members").get(0);
        assertThat(member.path("contentDigest").asText()).isEqualTo(contentDigest);
        assertThat(member.path("byteSize").asLong()).isEqualTo(byteSize);
        log.info("测试D contentDigest={} byteSize={} resultDigest={} manifestDigest={}",
                contentDigest, byteSize, firstArtifact.resultDigest(), firstArtifact.manifestDigest());
    }

    private WorkerOutputWriter.OutputArtifact persist(String content) {
        return adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, content);
    }

    private void rejectIfStoredContentDiffers() throws Exception {
        String expectedDigest = LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8));
        long expectedSize = CONTENT.getBytes(StandardCharsets.UTF_8).length;
        List<RegistrationRow> registrations = readRegistrations();
        List<String> dorisRows = readDorisContents();
        boolean registrationDiffers = registrations.stream().anyMatch(row ->
                !expectedDigest.equals(row.sha256()) || row.byteSize() != expectedSize);
        boolean dorisDiffers = dorisRows.stream().anyMatch(row -> !CONTENT.equals(row));
        if (registrations.size() > 1 || dorisRows.size() > 1 || registrationDiffers || dorisDiffers) {
            throw new IllegalStateException(
                    "固定测试身份已存在不同内容，已停止且未覆盖。taskId=" + TASK_ID);
        }
    }

    private RegistrationRow singleRegistration() {
        List<RegistrationRow> rows = readRegistrations();
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private List<RegistrationRow> readRegistrations() {
        return jdbc.query("""
                SELECT content_sha256, content_size_bytes, created_at
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> new RegistrationRow(
                rs.getString("content_sha256"),
                rs.getLong("content_size_bytes"),
                rs.getObject("created_at")),
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
    }

    private List<String> readDorisContents() throws Exception {
        try (Connection connection = doris.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT output_content
                     FROM data_platform_poc.poc_events
                     WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                     """)) {
            statement.setString(1, TASK_ID);
            statement.setString(2, ATTEMPT_ID);
            statement.setLong(3, FENCING_TOKEN);
            statement.setLong(4, CLAIM_GENERATION);
            try (ResultSet rows = statement.executeQuery()) {
                List<String> contents = new ArrayList<>();
                while (rows.next()) {
                    contents.add(rows.getString("output_content"));
                }
                return contents;
            }
        }
    }

    private void assertManifest(byte[] manifestBytes, String contentDigest) throws Exception {
        JsonNode manifest = mapper.readTree(manifestBytes);
        JsonNode member = manifest.path("members").get(0);
        assertThat(manifest.path("manifestVersion").asText()).isEqualTo("2");
        assertThat(manifest.path("taskId").asText()).isEqualTo(TASK_ID);
        assertThat(manifest.path("attemptId").asText()).isEqualTo(ATTEMPT_ID);
        assertThat(manifest.path("fencingToken").asLong()).isEqualTo(FENCING_TOKEN);
        assertThat(manifest.path("claimGeneration").asLong()).isEqualTo(CLAIM_GENERATION);
        assertThat(member.path("storageEngine").asText()).isEqualTo("DORIS");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-poc-events-v1");
        assertThat(member.path("physicalLocator").asText()).isEqualTo(LOCATOR);
        assertThat(member.path("contentDigest").asText()).isEqualTo(contentDigest);
        assertThat(member.path("byteSize").asLong())
                .isEqualTo(CONTENT.getBytes(StandardCharsets.UTF_8).length);
        assertThat(member.path("rowCount").asLong(-1)).isEqualTo(1);
        assertThat(member.path("schemaDigest").asText())
                .isEqualTo(com.mtx.dataplatform.contracts.poc.PocReadModel.workerOutputSchemaDigestV2());
    }

    private static String jdbcUrl(DataSource dataSource) {
        if (dataSource instanceof HikariDataSource hikari) {
            return hikari.getJdbcUrl();
        }
        throw new IllegalStateException("数据源不是 HikariDataSource");
    }

    private record RegistrationRow(String sha256, long byteSize, Object createdAt) {
    }
}
