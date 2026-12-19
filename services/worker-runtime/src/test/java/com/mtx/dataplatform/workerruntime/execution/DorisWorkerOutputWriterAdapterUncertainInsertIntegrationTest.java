package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 INSERT 已成功、客户端随后报告通信异常时的写后读取确认。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过，不创建 Doris 连接。
 * 每次测试运行使用独立身份。身份已存在时停止，不删除、不覆盖。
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
class DorisWorkerOutputWriterAdapterUncertainInsertIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(
            DorisWorkerOutputWriterAdapterUncertainInsertIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String COMMUNICATION_SQL_STATE = "08S01";
    private static final String TASK_ID = DorisIntegrationTestIdentity.task("dorisadpuncertain0001");
    private static final String ATTEMPT_ID = DorisIntegrationTestIdentity.attempt("attempt-adp-uncertain");
    private static final long FENCING_TOKEN = 61;
    private static final long CLAIM_GENERATION = 1;
    private static final String CONTENT = "{\"rows\":[{\"order_id\":\"adapter-uncertain-write-v1\"}]}";
    private static final String LOCATOR =
            "doris://data_platform_poc/poc_events/" + TASK_ID + "/" + ATTEMPT_ID + "/61/1";
    private static final String MANIFEST_REF =
            "localmanifest://" + TASK_ID + "/" + ATTEMPT_ID + "/61/1/manifest.json";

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
    private DorisWorkerOutputWriter dorisWriter;
    @Autowired
    private WorkerOutputRegistrationRepository registrations;

    private final ObjectMapper mapper = new ObjectMapper();
    private Path manifestRoot;
    private Path manifestFile;

    @BeforeAll
    void confirmTargetsAndAbsentIdentity() throws Exception {
        String mysqlUrl = jdbcUrl(mysql);
        String dorisUrl = jdbcUrl(doris);
        assertThat(mysqlUrl).contains("/" + MYSQL_DATABASE);
        assertThat(dorisUrl).doesNotContain("@").startsWith(POC_JDBC_URL);
        assertThat(mysql).isNotSameAs(doris);
        assertDatabase(mysql, MYSQL_DATABASE);
        assertDatabase(doris, "data_platform_poc");
        Path configuredRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "data-platform-doris-adapter-uncertain-it");
        Files.createDirectories(configuredRoot);
        manifestRoot = configuredRoot.toRealPath();
        manifestFile = manifestRoot.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN))
                .resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
        if (!readRegistrations().isEmpty()
                || !readDorisContents().isEmpty()
                || Files.exists(manifestFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("固定测试身份已存在，已停止且未覆盖。taskId=" + TASK_ID);
        }
        log.info("不确定写入集成测试目标已确认，mysqlDatabase={}，dorisTarget=192.168.0.198:9030/data_platform_poc，taskId={}，manifestRoot={}",
                MYSQL_DATABASE, TASK_ID, manifestRoot);
    }

    @Test
    void successfulInsertWithClientCommunicationFailureStillConfirmsTheRow() throws Exception {
        InsertThenClientFailure writer = new InsertThenClientFailure(doris, dorisWriter);
        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                writer,
                registrations,
                new LocalWorkerManifestWriter(manifestRoot, mapper));
        WorkerOutputWriter.OutputArtifact artifact = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);

        String contentDigest = LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8));
        long byteSize = CONTENT.getBytes(StandardCharsets.UTF_8).length;
        SQLException communications = (SQLException) writer.clientFailure().getCause();
        assertThat(writer.steps()).containsExactly(
                "initial-read:absent",
                "insert-returned",
                "client-exception:" + COMMUNICATION_SQL_STATE,
                "read-back:" + CONTENT);
        assertThat(writer.inserted().physicalLocator()).isEqualTo(LOCATOR);
        assertThat(writer.inserted().contentSha256()).isEqualTo(contentDigest);
        assertThat(writer.inserted().contentSizeBytes()).isEqualTo(byteSize);
        assertThat(writer.clientFailure()).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(communications.getSQLState()).isEqualTo(COMMUNICATION_SQL_STATE);
        assertThat(writer.writeCalls()).isEqualTo(1);

        RegistrationRow registration = singleRegistration();
        List<String> dorisRows = readDorisContents();
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        String manifestDigest = LocalWorkerOutputWriter.sha256Hex(manifestBytes);
        String resultDigest = LocalWorkerOutputWriter.workerResultDigest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest);

        assertThat(artifact.outputManifestRef()).isEqualTo(MANIFEST_REF);
        assertThat(artifact.resultDigest()).isEqualTo(resultDigest);
        assertThat(artifact.manifestDigest()).isEqualTo(manifestDigest);
        assertThat(registration.sha256()).isEqualTo(contentDigest);
        assertThat(registration.byteSize()).isEqualTo(byteSize);
        assertThat(dorisRows).containsExactly(CONTENT);
        assertManifest(manifestBytes, contentDigest, byteSize);
        assertThat(manifestFile.resolveSibling("output.json")).doesNotExist();
        try (var entries = Files.list(manifestFile.getParent())) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .containsExactly("manifest.json");
        }
        log.info("不确定写入确认 steps={} sqlState={} registrationSha256={} registrationBytes={} dorisRows={} contentDigest={} byteSize={} resultDigest={} manifestDigest={} manifest={}",
                writer.steps(),
                communications.getSQLState(),
                registration.sha256(),
                registration.byteSize(),
                dorisRows.size(),
                contentDigest,
                byteSize,
                resultDigest,
                manifestDigest,
                new String(manifestBytes, StandardCharsets.UTF_8));
    }

    private RegistrationRow singleRegistration() {
        List<RegistrationRow> rows = readRegistrations();
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private List<RegistrationRow> readRegistrations() {
        return jdbc.query("""
                SELECT content_sha256, content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> new RegistrationRow(
                rs.getString("content_sha256"),
                rs.getLong("content_size_bytes")),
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

    private void assertManifest(byte[] manifestBytes, String contentDigest, long byteSize) throws Exception {
        JsonNode manifest = mapper.readTree(manifestBytes);
        JsonNode member = manifest.path("members").get(0);
        assertThat(manifest.path("manifestVersion").asText()).isEqualTo("2");
        assertThat(manifest.path("taskId").asText()).isEqualTo(TASK_ID);
        assertThat(manifest.path("attemptId").asText()).isEqualTo(ATTEMPT_ID);
        assertThat(manifest.path("fencingToken").asLong()).isEqualTo(FENCING_TOKEN);
        assertThat(manifest.path("claimGeneration").asLong()).isEqualTo(CLAIM_GENERATION);
        assertThat(member).isNotNull();
        assertThat(member.path("storageEngine").asText()).isEqualTo("DORIS");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-poc-events-v1");
        assertThat(member.path("physicalLocator").asText()).isEqualTo(LOCATOR);
        assertThat(member.path("contentDigest").asText()).isEqualTo(contentDigest);
        assertThat(member.path("byteSize").asLong()).isEqualTo(byteSize);
    }

    private static void assertDatabase(DataSource dataSource, String database) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()")) {
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(database);
            }
        }
    }

    private static String jdbcUrl(DataSource dataSource) {
        if (dataSource instanceof HikariDataSource hikari) {
            return hikari.getJdbcUrl();
        }
        throw new IllegalStateException("数据源不是 HikariDataSource");
    }

    private record RegistrationRow(String sha256, long byteSize) {
    }

    /**
     * 第一次 write 先完成真实 INSERT，返回成功后再抛出 SQLState 08S01。
     * Adapter 只捕获 RuntimeException，因此这里抛出 JdbcTemplate 对连接异常的翻译结果。
     * 之后的读取和再次写入仍委托真实 Writer。
     */
    private static final class InsertThenClientFailure extends DorisWorkerOutputWriter {
        private final DorisWorkerOutputWriter delegate;
        private final List<String> steps = new ArrayList<>();
        private PhysicalOutput inserted;
        private RuntimeException clientFailure;
        private boolean insertReturned;
        private int writeCalls;

        private InsertThenClientFailure(DataSource dataSource, DorisWorkerOutputWriter delegate) {
            super(dataSource);
            this.delegate = delegate;
        }

        @Override
        public OutputRead readOutputContent(
                String taskId,
                String attemptId,
                long fencingToken,
                long claimGeneration
        ) {
            OutputRead result = delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
            if (insertReturned) {
                steps.add(result.present() ? "read-back:" + result.outputContent() : "read-back:absent");
            } else {
                steps.add(result.present() ? "initial-read:" + result.outputContent() : "initial-read:absent");
            }
            return result;
        }

        @Override
        public PhysicalOutput write(
                String taskId,
                String attemptId,
                long fencingToken,
                long claimGeneration,
                String outputContent
        ) {
            writeCalls++;
            if (insertReturned) {
                steps.add("insert-again");
                return delegate.write(taskId, attemptId, fencingToken, claimGeneration, outputContent);
            }
            PhysicalOutput written = delegate.write(
                    taskId, attemptId, fencingToken, claimGeneration, outputContent);
            inserted = written;
            insertReturned = true;
            steps.add("insert-returned");
            SQLException communications = new SQLNonTransientConnectionException(
                    "Communications link failure", COMMUNICATION_SQL_STATE);
            clientFailure = new DataAccessResourceFailureException(
                    "Communications link failure", communications);
            steps.add("client-exception:" + COMMUNICATION_SQL_STATE);
            throw clientFailure;
        }

        private List<String> steps() {
            return List.copyOf(steps);
        }

        private PhysicalOutput inserted() {
            return inserted;
        }

        private RuntimeException clientFailure() {
            return clientFailure;
        }

        private int writeCalls() {
            return writeCalls;
        }
    }
}
