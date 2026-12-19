package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * ClaimAware 调用真实 Adapter 时，物理 INSERT 被测试包装器拒绝。
 * 初始读取和写后读取都访问真实 Doris。包装器本身不是 Spring Bean。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过。身份不存在才执行，不删除已有数据。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.datasource.url=${WORKER_RUNTIME_CLAIM_AWARE_IT_DB_URL:jdbc:mysql://127.0.0.1:3306/worker_runtime_claim_aware_it_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=utf8}",
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false",
        "spring.main.allow-bean-definition-overriding=true",
        "platform.doris.enabled=true",
        "platform.doris.datasource.url=${DORIS_JDBC_URL}",
        "platform.doris.datasource.username=${DORIS_USERNAME}",
        "platform.doris.datasource.password=${DORIS_PASSWORD:}",
        "platform.doris.datasource.connection-timeout=${DORIS_CONNECTION_TIMEOUT:5000}",
        "worker-runtime.output.root=${java.io.tmpdir}/data-platform-doris-claimaware-failure-it"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClaimAwareDorisAdapterInsertFailureIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(
            ClaimAwareDorisAdapterInsertFailureIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_claim_aware_it_db";
    private static final String DORIS_DATABASE = "data_platform_poc";
    private static final String TASK_ID = DorisIntegrationTestIdentity.task("dorisadpclaimfail0001");
    private static final String ATTEMPT_ID = DorisIntegrationTestIdentity.attempt("attempt-adp-claim-fail");
    private static final long FENCING_TOKEN = 92;
    private static final long CLAIM_GENERATION = 1;
    private static final String CONTENT = "{\"rows\":[{\"order_id\":\"adapter-claim-insert-fail-v1\"}]}";
    private static final String CONFLICTING_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-claim-insert-conflict-v1\"}]}";
    private static final String RUNNER_ID = "runner-doris-claim-fail";
    private static final SimulatedInsertException INSERT_FAILURE = new SimulatedInsertException();
    private static final AtomicReference<InsertRefusal> GATE = new AtomicReference<>();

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
    private WorkerOutputRegistrationRepository registrations;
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
    void claimAwareKeepsRegistrationWhenPhysicalInsertFailsBeforeCommit() throws Exception {
        requireWrappedAdapter();
        refuseIfIdentityAlreadyExists();
        refuseIfAnotherWorkItemWouldBeClaimed();
        WorkerExecutionClaimRepository.Claim claim = claimNewWork();
        assertThat(claim.fencingToken()).isEqualTo(FENCING_TOKEN);
        assertThat(claim.claimGeneration()).isEqualTo(CLAIM_GENERATION);

        Throwable thrown = catchThrowable(() -> results.submit(claim, new ExecutionResultRequest(
                FENCING_TOKEN, "SUCCEEDED", CONTENT, null, null,
                "correlation-doris-claim-fail", "cause-doris-claim-fail")));

        InsertRefusal gate = GATE.get();
        assertThat(thrown).isSameAs(INSERT_FAILURE);
        assertThat(INSERT_FAILURE.getSuppressed()).isEmpty();
        assertThat(gate.steps).containsExactly("initial-read", "insert-exception", "read-back");
        assertThat(gate.initialPresent).isFalse();
        assertThat(gate.writeCalls).isEqualTo(1);
        assertThat(gate.delegatedWrites).isZero();
        assertThat(gate.readBackCalls).isEqualTo(1);
        assertThat(gate.writeInsideTransaction).isFalse();
        assertThat(gate.initialReadInsideTransaction).isFalse();
        assertThat(gate.readBackInsideTransaction).isFalse();

        String contentDigest = LocalWorkerOutputWriter.sha256Hex(CONTENT.getBytes(StandardCharsets.UTF_8));
        int byteSize = CONTENT.getBytes(StandardCharsets.UTF_8).length;
        assertRegistration(contentDigest, byteSize);
        assertThat(dorisRowCount()).isZero();
        assertThat(Files.exists(manifestDirectory())).isFalse();
        assertThat(resultCount()).isZero();
        assertThat(outboxCount()).isZero();
        assertThat(workStatus()).isEqualTo("RUNNING");
        assertThat(claimToken()).isEqualTo(claim.claimToken());
        assertThat(leaseStillValid()).isTrue();

        WorkerOutputRegistrationRepository.OutputRegistration retry = registrations.register(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        assertThat(retry.firstInsert()).isFalse();
        assertThat(retry.contentSha256()).isEqualTo(contentDigest);
        Throwable conflict = catchThrowable(() -> registrations.register(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONFLICTING_CONTENT));
        assertThat(conflict)
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class)
                .hasMessage("IMMUTABLE_OUTPUT_CONFLICT");
        assertThat(gate.writeCalls).isEqualTo(1);
        assertThat(gate.delegatedWrites).isZero();
        assertThat(dorisRowCount()).isZero();
        assertRegistration(contentDigest, byteSize);
        log.info(
                "ClaimAware Doris 写入失败路径已确认，taskId={}，attemptId={}，fencingToken={}，"
                        + "claimGeneration={}，registrationDigest={}，dorisRows=0，workStatus=RUNNING",
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest);
    }

    private void requireWrappedAdapter() {
        Object adapter = ReflectionTestUtils.getField(results, "outputWriter");
        assertThat(adapter).isInstanceOf(DorisWorkerOutputWriterAdapter.class);
        assertThat(ReflectionTestUtils.getField(adapter, "dorisWriter")).isSameAs(GATE.get());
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
        if (Files.exists(manifestDirectory())) {
            throw new IllegalStateException("Manifest 目录已存在，停止且不覆盖");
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

    private int dorisRowCount() {
        Integer count = new JdbcTemplate(doris).queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.poc_events
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        return count == null ? 0 : count;
    }

    private int resultCount() {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ? AND attempt_id = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID);
        return count == null ? 0 : count;
    }

    private int outboxCount() {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, TASK_ID);
        return count == null ? 0 : count;
    }

    private Path manifestDirectory() throws Exception {
        Path root = Path.of(outputRoot).toAbsolutePath().normalize();
        Path realRoot = Files.exists(root) ? root.toRealPath() : root;
        return realRoot.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN))
                .resolve(Long.toString(CLAIM_GENERATION));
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

    private boolean leaseStillValid() {
        Boolean valid = jdbc.queryForObject("""
                SELECT lease_until > UTC_TIMESTAMP(6)
                FROM worker_execution_work_item
                WHERE task_id = ? AND attempt_id = ?
                """, Boolean.class, TASK_ID, ATTEMPT_ID);
        return Boolean.TRUE.equals(valid);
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

    private static final class SimulatedInsertException extends RuntimeException {
        private SimulatedInsertException() {
            super("SIMULATED_DORIS_INSERT_FAILURE");
        }
    }

    /**
     * 只包装物理 Writer。初始读取和写后读取委托真实 Doris，write 不执行 INSERT。
     */
    private static final class InsertRefusal extends DorisWorkerOutputWriter {
        private final DorisWorkerOutputWriter delegate;
        private final SimulatedInsertException insertFailure;
        private final List<String> steps = new ArrayList<>();
        private boolean initialPresent;
        private boolean initialReadInsideTransaction;
        private boolean writeInsideTransaction;
        private boolean readBackInsideTransaction;
        private int writeCalls;
        private int delegatedWrites;
        private int readBackCalls;

        private InsertRefusal(
                DataSource dataSource,
                DorisWorkerOutputWriter delegate,
                SimulatedInsertException insertFailure
        ) {
            super(dataSource);
            this.delegate = delegate;
            this.insertFailure = insertFailure;
        }

        @Override
        public OutputRead readOutputContent(
                String taskId, String attemptId, long fencingToken, long claimGeneration
        ) {
            if (writeCalls == 0) {
                initialReadInsideTransaction = TransactionSynchronizationManager.isActualTransactionActive();
                steps.add("initial-read");
                OutputRead read = delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
                initialPresent = read.present();
                return read;
            }
            readBackCalls++;
            readBackInsideTransaction = TransactionSynchronizationManager.isActualTransactionActive();
            steps.add("read-back");
            return delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
        }

        @Override
        public PhysicalOutput write(
                String taskId, String attemptId, long fencingToken, long claimGeneration, String outputContent
        ) {
            writeCalls++;
            writeInsideTransaction = TransactionSynchronizationManager.isActualTransactionActive();
            steps.add("insert-exception");
            throw insertFailure;
        }
    }

    @TestConfiguration
    static class WrappedAdapterConfiguration {
        @Bean(name = ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME)
        WorkerOutputWriter claimAwareWorkerOutputWriter(
                DorisWorkerOutputWriter dorisWriter,
                @Qualifier("dorisDataSource") DataSource doris,
                WorkerOutputRegistrationRepository registrationRepository,
                ObjectMapper mapper,
                @Value("${worker-runtime.output.root}") String outputRoot
        ) throws IOException {
            Path configured = Path.of(outputRoot).toAbsolutePath().normalize();
            Files.createDirectories(configured);
            InsertRefusal gate = new InsertRefusal(doris, dorisWriter, INSERT_FAILURE);
            GATE.set(gate);
            return new DorisWorkerOutputWriterAdapter(
                    gate,
                    registrationRepository,
                    new LocalWorkerManifestWriter(configured.toRealPath(), mapper));
        }
    }
}
