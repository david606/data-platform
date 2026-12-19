package com.mtx.dataplatform.workerruntime.execution;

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
 * INSERT 异常后写后读取不存在，以及写后读取也失败时，保留原始 INSERT 异常。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过，不创建 Doris 连接。
 * 两个固定身份必须事先全部不存在。已存在时停止，不删除、不覆盖。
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
class DorisWorkerOutputWriterAdapterInsertAndReadBackFailureIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(
            DorisWorkerOutputWriterAdapterInsertAndReadBackFailureIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String DORIS_DATABASE = "data_platform_poc";
    private static final String INSERT_FAILURE_MESSAGE = "SIMULATED_DORIS_INSERT_FAILURE";
    private static final String READ_BACK_FAILURE_MESSAGE = "SIMULATED_DORIS_READ_BACK_FAILURE";
    private static final ClaimIdentity ABSENT = new ClaimIdentity(
            DorisIntegrationTestIdentity.task("dorisadpinsreadabsent"), DorisIntegrationTestIdentity.attempt("attempt-adp-insread-absent"), 71, 1,
            "{\"rows\":[{\"order_id\":\"adapter-insert-readback-absent-v1\"}]}");
    private static final ClaimIdentity READ_FAILS = new ClaimIdentity(
            DorisIntegrationTestIdentity.task("dorisadpinsreadfail"), DorisIntegrationTestIdentity.attempt("attempt-adp-insread-fail"), 72, 1,
            "{\"rows\":[{\"order_id\":\"adapter-insert-readback-fail-v1\"}]}");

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
    void confirmTargetsAndAbsentIdentities() throws Exception {
        String mysqlUrl = jdbcUrl(mysql);
        String dorisUrl = jdbcUrl(doris);
        assertThat(mysqlUrl).contains("/" + MYSQL_DATABASE);
        assertThat(dorisUrl).doesNotContain("@").startsWith(POC_JDBC_URL);
        assertThat(mysql).isNotSameAs(doris);
        assertDatabase(mysql, MYSQL_DATABASE);
        assertDatabase(doris, DORIS_DATABASE);
        Path configuredRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "data-platform-doris-adapter-insert-readback-failure-it");
        Files.createDirectories(configuredRoot);
        manifestRoot = configuredRoot.toRealPath();
        requireIdentityAbsent(ABSENT);
        requireIdentityAbsent(READ_FAILS);
        log.info("双重失败集成测试目标已确认，mysqlDatabase={}，dorisDatabase={}，dorisTarget=192.168.0.198:9030/data_platform_poc，manifestRoot={}",
                MYSQL_DATABASE, DORIS_DATABASE, manifestRoot);
    }

    @Test
    @Order(1)
    void propagatesInsertFailureWhenReadBackConfirmsNoPhysicalRow() throws Exception {
        requireIdentityAbsent(ABSENT);
        SimulatedInsertException insertFailure = new SimulatedInsertException(INSERT_FAILURE_MESSAGE);
        FailureGate gate = new FailureGate(doris, dorisWriter, insertFailure, null);
        DorisWorkerOutputWriterAdapter adapter = adapter(gate);
        WorkerOutputWriter.OutputArtifact[] returned = new WorkerOutputWriter.OutputArtifact[1];

        Throwable thrown = catchThrowable(() -> returned[0] = adapter.persistForClaim(
                ABSENT.taskId(), ABSENT.attemptId(), ABSENT.fencingToken(), ABSENT.claimGeneration(),
                ABSENT.content()));

        assertThat(returned[0]).isNull();
        assertThat(thrown).isSameAs(insertFailure);
        assertThat(insertFailure.getSuppressed()).isEmpty();
        assertThat(gate.steps()).containsExactly(
                "initial-read:absent",
                "insert-exception",
                "read-back:absent");
        assertThat(gate.initialReads()).isEqualTo(1);
        assertThat(gate.writeCalls()).isEqualTo(1);
        assertThat(gate.readBackCalls()).isEqualTo(1);
        assertThat(gate.delegatedWrites()).isZero();
        assertStoredFailure(ABSENT);
        log.info("测试A steps={} thrownSameAsInsert={} insertType={} suppressedCount=0 registrationSha256={} registrationBytes={} dorisRows=0 manifestDirectoryExists=false",
                gate.steps(),
                thrown == insertFailure,
                insertFailure.getClass().getName(),
                singleRegistration(ABSENT).sha256(),
                singleRegistration(ABSENT).byteSize());
    }

    @Test
    @Order(2)
    void preservesInsertFailureAndSuppressesReadBackFailure() throws Exception {
        requireIdentityAbsent(READ_FAILS);
        SimulatedInsertException insertFailure = new SimulatedInsertException(INSERT_FAILURE_MESSAGE);
        SimulatedReadBackException readBackFailure = new SimulatedReadBackException(READ_BACK_FAILURE_MESSAGE);
        FailureGate gate = new FailureGate(doris, dorisWriter, insertFailure, readBackFailure);
        DorisWorkerOutputWriterAdapter adapter = adapter(gate);
        WorkerOutputWriter.OutputArtifact[] returned = new WorkerOutputWriter.OutputArtifact[1];

        Throwable thrown = catchThrowable(() -> returned[0] = adapter.persistForClaim(
                READ_FAILS.taskId(), READ_FAILS.attemptId(), READ_FAILS.fencingToken(),
                READ_FAILS.claimGeneration(), READ_FAILS.content()));

        assertThat(returned[0]).isNull();
        assertThat(thrown).isSameAs(insertFailure);
        assertThat(thrown).isNotSameAs(readBackFailure);
        assertThat(insertFailure.getSuppressed()).containsExactly(readBackFailure);
        assertThat(gate.steps()).containsExactly(
                "initial-read:absent",
                "insert-exception",
                "read-back-exception");
        assertThat(gate.initialReads()).isEqualTo(1);
        assertThat(gate.writeCalls()).isEqualTo(1);
        assertThat(gate.readBackCalls()).isEqualTo(1);
        assertThat(gate.delegatedWrites()).isZero();
        assertThat(gate.delegatedReadBacks()).isZero();
        assertStoredFailure(READ_FAILS);
        log.info("测试B steps={} thrownSameAsInsert={} insertType={} suppressedType={} suppressedSameAsReadBack={} registrationSha256={} registrationBytes={} dorisRows=0 manifestDirectoryExists=false",
                gate.steps(),
                thrown == insertFailure,
                insertFailure.getClass().getName(),
                readBackFailure.getClass().getName(),
                insertFailure.getSuppressed()[0] == readBackFailure,
                singleRegistration(READ_FAILS).sha256(),
                singleRegistration(READ_FAILS).byteSize());
    }

    private DorisWorkerOutputWriterAdapter adapter(DorisWorkerOutputWriter writer) {
        return new DorisWorkerOutputWriterAdapter(
                writer,
                registrations,
                new LocalWorkerManifestWriter(manifestRoot, mapper));
    }

    private void requireIdentityAbsent(ClaimIdentity identity) throws Exception {
        Path directory = identity.directory(manifestRoot);
        boolean manifestDirectoryExists = Files.exists(directory, LinkOption.NOFOLLOW_LINKS);
        boolean manifestFileExists = Files.exists(
                directory.resolve("manifest.json"), LinkOption.NOFOLLOW_LINKS);
        int registrationRows = readRegistrations(identity).size();
        int dorisRows = readDorisContents(identity).size();
        if (registrationRows != 0 || dorisRows != 0 || manifestDirectoryExists || manifestFileExists) {
            throw new IllegalStateException("固定测试身份已存在，已停止且未覆盖。taskId="
                    + identity.taskId()
                    + "，registrationRows=" + registrationRows
                    + "，dorisRows=" + dorisRows
                    + "，manifestDirectoryExists=" + manifestDirectoryExists
                    + "，manifestFileExists=" + manifestFileExists);
        }
    }

    private void assertStoredFailure(ClaimIdentity identity) throws Exception {
        String digest = LocalWorkerOutputWriter.sha256Hex(identity.content().getBytes(StandardCharsets.UTF_8));
        long byteSize = identity.content().getBytes(StandardCharsets.UTF_8).length;
        RegistrationRow registration = singleRegistration(identity);
        assertThat(registration.sha256()).isEqualTo(digest);
        assertThat(registration.byteSize()).isEqualTo(byteSize);
        assertThat(readDorisContents(identity)).isEmpty();
        assertManifestNotPublished(identity);
    }

    private void assertManifestNotPublished(ClaimIdentity identity) throws IOException {
        Path directory = identity.directory(manifestRoot);
        assertThat(Files.exists(directory.resolve("manifest.json"), LinkOption.NOFOLLOW_LINKS)).isFalse();
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var entries = Files.list(directory)) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList()).isEmpty();
        }
    }

    private RegistrationRow singleRegistration(ClaimIdentity identity) {
        List<RegistrationRow> rows = readRegistrations(identity);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private List<RegistrationRow> readRegistrations(ClaimIdentity identity) {
        return jdbc.query("""
                SELECT content_sha256, content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> new RegistrationRow(
                rs.getString("content_sha256"),
                rs.getLong("content_size_bytes")),
                identity.taskId(), identity.attemptId(), identity.fencingToken(), identity.claimGeneration());
    }

    private List<String> readDorisContents(ClaimIdentity identity) throws Exception {
        try (Connection connection = doris.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT output_content
                     FROM data_platform_poc.poc_events
                     WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                     """)) {
            statement.setString(1, identity.taskId());
            statement.setString(2, identity.attemptId());
            statement.setLong(3, identity.fencingToken());
            statement.setLong(4, identity.claimGeneration());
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
     * 预先创建的 INSERT 异常。测试用它确认 Adapter 传播的是同一个对象。
     */
    static final class SimulatedInsertException extends RuntimeException {
        private SimulatedInsertException(String message) {
            super(message);
        }
    }

    /**
     * 预先创建的写后读取异常。只允许出现在 INSERT 异常的 suppressed 中。
     */
    static final class SimulatedReadBackException extends RuntimeException {
        private SimulatedReadBackException(String message) {
            super(message);
        }
    }

    /**
     * 初始查询委托真实 Doris。write 只抛出预先创建的异常，不执行真实 INSERT。
     * readBackFailure 为空时，写后读取继续委托真实 Doris；否则抛出该异常且不再查询。
     */
    private static final class FailureGate extends DorisWorkerOutputWriter {
        private final DorisWorkerOutputWriter delegate;
        private final RuntimeException insertFailure;
        private final RuntimeException readBackFailure;
        private final List<String> steps = new ArrayList<>();
        private boolean insertInvoked;
        private int initialReads;
        private int writeCalls;
        private int readBackCalls;
        private int delegatedWrites;
        private int delegatedReadBacks;

        private FailureGate(
                DataSource dataSource,
                DorisWorkerOutputWriter delegate,
                RuntimeException insertFailure,
                RuntimeException readBackFailure
        ) {
            super(dataSource);
            this.delegate = delegate;
            this.insertFailure = insertFailure;
            this.readBackFailure = readBackFailure;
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
            if (readBackFailure != null) {
                steps.add("read-back-exception");
                throw readBackFailure;
            }
            OutputRead result = delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
            delegatedReadBacks++;
            steps.add(result.present() ? "read-back:present" : "read-back:absent");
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
