package com.mtx.dataplatform.workerruntime.execution;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * INSERT 异常后，写后读取抛出多行歧义异常时保留原始 INSERT 异常。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过，不创建 Doris 连接。
 * 固定身份必须事先不存在。已存在时停止，不删除、不覆盖。
 * 不向 Doris 写入重复行。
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
class DorisWorkerOutputWriterAdapterAmbiguousReadBackIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(
            DorisWorkerOutputWriterAdapterAmbiguousReadBackIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String DORIS_DATABASE = "data_platform_poc";
    private static final String INSERT_FAILURE_MESSAGE = "SIMULATED_DORIS_INSERT_FAILURE";
    private static final ClaimIdentity IDENTITY = new ClaimIdentity(
            DorisIntegrationTestIdentity.task("dorisadpambiguous0001"),
            DorisIntegrationTestIdentity.attempt("attempt-adp-ambiguous"), 81, 1,
            "{\"rows\":[{\"order_id\":\"adapter-ambiguous-readback-v1\"}]}");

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

    @BeforeAll
    void confirmTargetsAndAbsentIdentity() throws Exception {
        String mysqlUrl = jdbcUrl(mysql);
        String dorisUrl = jdbcUrl(doris);
        assertThat(mysqlUrl).contains("/" + MYSQL_DATABASE);
        assertThat(dorisUrl).doesNotContain("@").startsWith(POC_JDBC_URL);
        assertThat(mysql).isNotSameAs(doris);
        assertDatabase(mysql, MYSQL_DATABASE);
        assertDatabase(doris, DORIS_DATABASE);
        Path configuredRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "data-platform-doris-adapter-ambiguous-readback-it");
        Files.createDirectories(configuredRoot);
        manifestRoot = configuredRoot.toRealPath();
        requireIdentityAbsent();
        log.info("歧义读取集成测试目标已确认，mysqlDatabase={}，dorisDatabase={}，dorisTarget=192.168.0.198:9030/data_platform_poc，manifestRoot={}",
                MYSQL_DATABASE, DORIS_DATABASE, manifestRoot);
    }

    @Test
    void propagatesAmbiguousReadBackFailureAndSuppressesInsertFailure() throws Exception {
        requireIdentityAbsent();
        SimulatedInsertException insertFailure = new SimulatedInsertException(INSERT_FAILURE_MESSAGE);
        DorisWorkerOutputWriter.AmbiguousOutputException ambiguous =
                new DorisWorkerOutputWriter.AmbiguousOutputException();
        AmbiguousReadBackGate gate = new AmbiguousReadBackGate(doris, dorisWriter, insertFailure, ambiguous);
        DorisWorkerOutputWriterAdapter adapter = new DorisWorkerOutputWriterAdapter(
                gate,
                registrations,
                new LocalWorkerManifestWriter(manifestRoot, mapper));
        WorkerOutputWriter.OutputArtifact[] returned = new WorkerOutputWriter.OutputArtifact[1];

        Throwable thrown = catchThrowable(() -> returned[0] = adapter.persistForClaim(
                IDENTITY.taskId(), IDENTITY.attemptId(), IDENTITY.fencingToken(), IDENTITY.claimGeneration(),
                IDENTITY.content()));

        assertThat(returned[0]).isNull();
        assertThat(thrown)
                .isInstanceOf(DorisWorkerOutputWriter.AmbiguousOutputException.class)
                .isSameAs(ambiguous);
        assertThat(ambiguous.getSuppressed()).containsExactly(insertFailure);
        assertThat(insertFailure.getSuppressed()).isEmpty();
        assertThat(insertFailure).hasMessage(INSERT_FAILURE_MESSAGE);
        assertThat(gate.steps()).containsExactly(
                "initial-read:absent",
                "insert-exception",
                "read-back-ambiguous");
        assertThat(gate.initialReads()).isEqualTo(1);
        assertThat(gate.writeCalls()).isEqualTo(1);
        assertThat(gate.readBackCalls()).isEqualTo(1);
        assertThat(gate.delegatedWrites()).isZero();
        assertThat(gate.delegatedReadBacks()).isZero();

        String digest = LocalWorkerOutputWriter.sha256Hex(IDENTITY.content().getBytes(StandardCharsets.UTF_8));
        long byteSize = IDENTITY.content().getBytes(StandardCharsets.UTF_8).length;
        List<RegistrationRow> registrations = readRegistrations();
        assertThat(registrations).hasSize(1);
        assertThat(registrations.get(0).sha256()).isEqualTo(digest);
        assertThat(registrations.get(0).byteSize()).isEqualTo(byteSize);
        assertThat(readDorisContents()).isEmpty();
        assertManifestNotPublished();
        log.info("歧义读取确认 steps={} thrownSameAsAmbiguous={} ambiguousType={} suppressedSameAsInsert={} registrationSha256={} registrationBytes={} dorisRows=0 manifestDirectoryExists=false",
                gate.steps(),
                thrown == ambiguous,
                ambiguous.getClass().getName(),
                ambiguous.getSuppressed()[0] == insertFailure,
                registrations.get(0).sha256(),
                registrations.get(0).byteSize());
    }

    private void requireIdentityAbsent() throws Exception {
        Path directory = IDENTITY.directory(manifestRoot);
        boolean manifestDirectoryExists = Files.exists(directory, LinkOption.NOFOLLOW_LINKS);
        boolean manifestFileExists = Files.exists(
                directory.resolve("manifest.json"), LinkOption.NOFOLLOW_LINKS);
        int registrationRows = readRegistrations().size();
        int dorisRows = readDorisContents().size();
        if (registrationRows != 0 || dorisRows != 0 || manifestDirectoryExists || manifestFileExists) {
            throw new IllegalStateException("固定测试身份已存在，已停止且未覆盖。taskId="
                    + IDENTITY.taskId()
                    + "，registrationRows=" + registrationRows
                    + "，dorisRows=" + dorisRows
                    + "，manifestDirectoryExists=" + manifestDirectoryExists
                    + "，manifestFileExists=" + manifestFileExists);
        }
    }

    private void assertManifestNotPublished() throws IOException {
        Path directory = IDENTITY.directory(manifestRoot);
        assertThat(Files.exists(directory.resolve("manifest.json"), LinkOption.NOFOLLOW_LINKS)).isFalse();
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var entries = Files.list(directory)) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList()).isEmpty();
        }
    }

    private List<RegistrationRow> readRegistrations() {
        return jdbc.query("""
                SELECT content_sha256, content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> new RegistrationRow(
                rs.getString("content_sha256"),
                rs.getLong("content_size_bytes")),
                IDENTITY.taskId(), IDENTITY.attemptId(), IDENTITY.fencingToken(), IDENTITY.claimGeneration());
    }

    private List<String> readDorisContents() throws Exception {
        try (Connection connection = doris.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT output_content
                     FROM data_platform_poc.poc_events
                     WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                     """)) {
            statement.setString(1, IDENTITY.taskId());
            statement.setString(2, IDENTITY.attemptId());
            statement.setLong(3, IDENTITY.fencingToken());
            statement.setLong(4, IDENTITY.claimGeneration());
            try (ResultSet rows = statement.executeQuery()) {
                List<String> contents = new ArrayList<>();
                while (rows.next()) {
                    contents.add(rows.getString("output_content"));
                }
                return contents;
            }
        }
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

    private record ClaimIdentity(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String content
    ) {
        private Path directory(Path root) {
            return root.resolve(taskId).resolve(attemptId)
                    .resolve(Long.toString(fencingToken))
                    .resolve(Long.toString(claimGeneration));
        }
    }

    private record RegistrationRow(String sha256, long byteSize) {
    }

    /**
     * 预先创建的 INSERT 异常。只允许出现在歧义异常的 suppressed 中。
     */
    static final class SimulatedInsertException extends RuntimeException {
        private SimulatedInsertException(String message) {
            super(message);
        }
    }

    /**
     * 初始查询委托真实 Doris。write 不执行真实 INSERT。
     * 写后读取抛出预先创建的 AmbiguousOutputException，不再查询 Doris。
     */
    private static final class AmbiguousReadBackGate extends DorisWorkerOutputWriter {
        private final DorisWorkerOutputWriter delegate;
        private final RuntimeException insertFailure;
        private final DorisWorkerOutputWriter.AmbiguousOutputException ambiguous;
        private final List<String> steps = new ArrayList<>();
        private boolean insertInvoked;
        private int initialReads;
        private int writeCalls;
        private int readBackCalls;
        private int delegatedWrites;
        private int delegatedReadBacks;

        private AmbiguousReadBackGate(
                DataSource dataSource,
                DorisWorkerOutputWriter delegate,
                RuntimeException insertFailure,
                DorisWorkerOutputWriter.AmbiguousOutputException ambiguous
        ) {
            super(dataSource);
            this.delegate = delegate;
            this.insertFailure = insertFailure;
            this.ambiguous = ambiguous;
        }

        @Override
        public OutputRead readOutputContent(
                String taskId,
                String attemptId,
                long fencingToken,
                long claimGeneration
        ) {
            if (!insertInvoked) {
                OutputRead result = delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
                initialReads++;
                steps.add(result.present() ? "initial-read:present" : "initial-read:absent");
                return result;
            }
            readBackCalls++;
            steps.add("read-back-ambiguous");
            throw ambiguous;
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
            insertInvoked = true;
            steps.add("insert-exception");
            throw insertFailure;
        }

        private List<String> steps() {
            return List.copyOf(steps);
        }

        private int initialReads() {
            return initialReads;
        }

        private int writeCalls() {
            return writeCalls;
        }

        private int readBackCalls() {
            return readBackCalls;
        }

        private int delegatedWrites() {
            return delegatedWrites;
        }

        private int delegatedReadBacks() {
            return delegatedReadBacks;
        }
    }
}
