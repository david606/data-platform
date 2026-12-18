package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 不可变登记、真实 Doris ODS 写入/读取和真实 Manifest 的端到端适配器验证。
 * 仅在明确设置 DORIS_IT_ENABLED=true 时运行；目标严格限定为 data_platform_poc。
 * 固定 Claim 身份允许同内容重试，不删除、不覆盖已有数据。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false",
        "platform.doris.enabled=true",
        "platform.doris.datasource.url=${DORIS_JDBC_URL}",
        "platform.doris.datasource.username=${DORIS_USERNAME}",
        "platform.doris.datasource.password=${DORIS_PASSWORD:}",
        "platform.doris.datasource.connection-timeout=${DORIS_CONNECTION_TIMEOUT:5000}"
})
class DorisOdsOrderWriterAdapterIntegrationTest {

    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String TASK_ID = "dorisodsorderpoc0001";
    private static final String ATTEMPT_ID = "attempt-ods-1";
    private static final long FENCING_TOKEN = 51;
    private static final long CLAIM_GENERATION = 1;
    private static final String RAW_DIGEST = "a".repeat(64);
    private static final String OUTPUT = """
            {"output_type":"ODS_ORDER_POC_V1","rows":[{"order_id":"ORDER-ODS-POC-001",
            "input_ref":"ingestion-record/ods-poc-1","input_version":"v1",
            "input_content_type":"application/json","raw_payload_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]}
            """;

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris ODS 集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            String withoutQuery = url.split("\\?", 2)[0];
            if (url.indexOf('@') >= 0 || !POC_JDBC_URL.equals(withoutQuery)) {
                throw new IllegalStateException("Doris ODS 集成测试目标不是 data_platform_poc，已停止且未连接");
            }
        }
    }

    @TempDir
    static Path temporaryDirectory;

    @Autowired
    private DataSource mysql;

    @Autowired
    @Qualifier("dorisDataSource")
    private DataSource doris;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DorisWorkerOutputWriter legacyWriter;

    @Autowired
    private DorisOdsOrderWriter odsWriter;

    @Autowired
    private WorkerOutputRegistrationRepository registrations;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;

    @BeforeAll
    void confirmIsolatedTargetsAndExistingIdentity() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo(MYSQL_DATABASE);
        try (Connection connection = doris.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()");
             ResultSet rows = statement.executeQuery()) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).isEqualTo("data_platform_poc");
        }
        assertThat(mysql).isNotSameAs(doris);

        adapter = new DorisWorkerOutputWriterAdapter(
                legacyWriter,
                odsWriter,
                registrations,
                new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), mapper),
                mapper);
        manifestPath = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
    }

    @Test
    @Order(1)
    void writesAndConfirmsOneOdsOrderRowAndAllowsSameContentRetry() throws Exception {
        WorkerOutputWriter.OutputArtifact first = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        WorkerOutputWriter.OutputArtifact retry = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);

        assertThat(retry.manifestDigest()).isEqualTo(first.manifestDigest());
        assertThat(Files.readAllBytes(manifestPath)).isEqualTo(manifestBytes);

        DorisOdsOrderWriter.ReadResult read = odsWriter.read(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        assertThat(read.present()).isTrue();
        assertThat(read.row()).isEqualTo(expectedRow());

        JsonNode member = mapper.readTree(manifestBytes).path("members").get(0);
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_order_poc/"
                        + TASK_ID + "/" + ATTEMPT_ID + "/51/1");
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsOrderPocRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedRow().canonicalBytes().length);
    }

    @Test
    @Order(2)
    void rejectsDifferentContentForTheSameClaimWithoutOverwritingTheOdsRow() {
        String changed = OUTPUT.replace("ORDER-ODS-POC-001", "ORDER-ODS-POC-CHANGED");
        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, changed))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThat(odsWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION).row())
                .isEqualTo(expectedRow());
    }


    @Test
    @Order(3)
    void storesTheSameBusinessOrderIdUnderAnotherClaimIdentity() {
        String secondTaskId = "dorisodsorderpoc0002";
        String secondAttemptId = "attempt-ods-2";
        long secondFencingToken = 52;
        long secondClaimGeneration = 1;

        adapter.persistForClaim(
                secondTaskId, secondAttemptId, secondFencingToken, secondClaimGeneration, OUTPUT);

        OdsOrderPocRow secondRow = new OdsOrderPocRow(
                secondTaskId, secondAttemptId, secondFencingToken, secondClaimGeneration,
                "ORDER-ODS-POC-001", "ingestion-record/ods-poc-1", "v1",
                "application/json", RAW_DIGEST);
        assertThat(odsWriter.read(
                secondTaskId, secondAttemptId, secondFencingToken, secondClaimGeneration).row())
                .isEqualTo(secondRow);
        // 业务订单行位于 Doris；jdbc 是 Worker Runtime 的 MySQL 元数据库连接。
        Integer rowsForOrder = new JdbcTemplate(doris).queryForObject(
                "SELECT COUNT(*) FROM data_platform_poc.ods_order_poc WHERE order_id = ?",
                Integer.class, "ORDER-ODS-POC-001");
        assertThat(rowsForOrder).isGreaterThanOrEqualTo(2);
    }

    @Test
    @Order(4)
    void confirmsCommittedDorisInsertWhenClientReceivesAnException() throws Exception {
        String taskId = "dorisodsambiguous0001";
        String attemptId = "attempt-ambiguous-1";
        long fencingToken = 61;
        long claimGeneration = 1;
        String output = outputFor("ORDER-ODS-AMBIGUOUS", "ingestion/ambiguous-1", "b".repeat(64));
        DorisOdsOrderWriter faultingWriter = new DorisOdsOrderWriter(
                dataSourceWithInsertFailure(doris, true));

        WorkerOutputWriter.OutputArtifact artifact = adapterFor(
                faultingWriter, taskId, attemptId, fencingToken, claimGeneration)
                .persistForClaim(taskId, attemptId, fencingToken, claimGeneration, output);

        assertThat(artifact.outputManifestRef()).startsWith("localmanifest://");
        OdsOrderPocRow physical = odsWriter.read(taskId, attemptId, fencingToken, claimGeneration).row();
        assertThat(physical.orderId()).isEqualTo("ORDER-ODS-AMBIGUOUS");
        assertThat(Files.exists(manifestPathFor(taskId, attemptId, fencingToken, claimGeneration))).isTrue();
    }

    @Test
    @Order(5)
    void doesNotWriteManifestWhenDorisInsertFailsBeforePhysicalWrite() {
        String taskId = "dorisodsfailed0001";
        String attemptId = "attempt-failed-1";
        long fencingToken = 62;
        long claimGeneration = 1;
        String output = outputFor("ORDER-ODS-FAILED", "ingestion/failed-1", "c".repeat(64));
        DorisOdsOrderWriter faultingWriter = new DorisOdsOrderWriter(
                dataSourceWithInsertFailure(doris, false));

        assertThatThrownBy(() -> adapterFor(faultingWriter, taskId, attemptId, fencingToken, claimGeneration)
                .persistForClaim(taskId, attemptId, fencingToken, claimGeneration, output))
                .isInstanceOf(RuntimeException.class);

        assertThat(odsWriter.read(taskId, attemptId, fencingToken, claimGeneration).present()).isFalse();
        assertThat(Files.exists(manifestPathFor(taskId, attemptId, fencingToken, claimGeneration))).isFalse();
    }

    @Test
    @Order(6)
    void rejectsMismatchedExistingDorisRowWithoutWritingManifest() {
        String taskId = "dorisodsconflict0001";
        String attemptId = "attempt-conflict-1";
        long fencingToken = 63;
        long claimGeneration = 1;
        OdsOrderPocRow existing = new OdsOrderPocRow(
                taskId, attemptId, fencingToken, claimGeneration,
                "ORDER-ODS-EXISTING", "ingestion/existing-1", "v1",
                "application/json", "d".repeat(64));
        odsWriter.write(existing);

        String output = outputFor("ORDER-ODS-REQUESTED", "ingestion/requested-1", "e".repeat(64));
        assertThatThrownBy(() -> adapterFor(odsWriter, taskId, attemptId, fencingToken, claimGeneration)
                .persistForClaim(taskId, attemptId, fencingToken, claimGeneration, output))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);

        assertThat(odsWriter.read(taskId, attemptId, fencingToken, claimGeneration).row()).isEqualTo(existing);
        assertThat(Files.exists(manifestPathFor(taskId, attemptId, fencingToken, claimGeneration))).isFalse();
    }

    private DorisWorkerOutputWriterAdapter adapterFor(
            DorisOdsOrderWriter writer, String taskId, String attemptId,
            long fencingToken, long claimGeneration) throws Exception {
        Path directory = temporaryDirectory.toRealPath();
        return new DorisWorkerOutputWriterAdapter(
                legacyWriter, writer, registrations,
                new LocalWorkerManifestWriter(directory, mapper), mapper);
    }

    private Path manifestPathFor(
            String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return temporaryDirectory.resolve(taskId).resolve(attemptId)
                .resolve(Long.toString(fencingToken)).resolve(Long.toString(claimGeneration))
                .resolve("manifest.json");
    }

    private static String outputFor(String orderId, String inputRef, String digest) {
        return """
                {"output_type":"ODS_ORDER_POC_V1","rows":[{"order_id":"%s",
                "input_ref":"%s","input_version":"v1",
                "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(orderId, inputRef, digest);
    }

    /**
     * 通过 JDBC 代理模拟 INSERT 请求在客户端边界失败：
     * afterExecution=true 表示 Doris 已执行 INSERT 后客户端才收到异常；
     * false 表示 INSERT 发出前失败。SELECT 始终直连真实 Doris。
     */
    private static DataSource dataSourceWithInsertFailure(DataSource delegate, boolean afterExecution) {
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    Object result = invoke(delegate, method, args);
                    if (result instanceof Connection connection) {
                        return Proxy.newProxyInstance(
                                Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                                (connectionProxy, connectionMethod, connectionArgs) -> {
                                    Object connectionResult = invoke(connection, connectionMethod, connectionArgs);
                                    if (connectionResult instanceof PreparedStatement statement) {
                                        return Proxy.newProxyInstance(
                                                PreparedStatement.class.getClassLoader(),
                                                new Class<?>[]{PreparedStatement.class},
                                                (statementProxy, statementMethod, statementArgs) -> {
                                                    if ("executeUpdate".equals(statementMethod.getName())
                                                            && !afterExecution) {
                                                        throw new SQLException("simulated pre-execution transport failure");
                                                    }
                                                    Object statementResult = invoke(
                                                            statement, statementMethod, statementArgs);
                                                    if ("executeUpdate".equals(statementMethod.getName())
                                                            && afterExecution) {
                                                        throw new SQLException("simulated lost INSERT response");
                                                    }
                                                    return statementResult;
                                                });
                                    }
                                    return connectionResult;
                                });
                    }
                    return result;
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args)
            throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }

    private static OdsOrderPocRow expectedRow() {
        return new OdsOrderPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "ORDER-ODS-POC-001", "ingestion-record/ods-poc-1", "v1",
                "application/json", RAW_DIGEST);
    }
}
