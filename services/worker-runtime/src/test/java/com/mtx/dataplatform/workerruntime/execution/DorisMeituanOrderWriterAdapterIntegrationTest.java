package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 不可变登记、真实 Doris 美团订单写入/读取与真实 Manifest 的端到端验证。
 *
 * <p>仅在明确设置 {@code DORIS_IT_ENABLED=true} 时运行；目标严格限定为
 * {@code data_platform_poc}。每次运行使用新的 Claim 身份，不清理、不覆盖历史证据，
 * 并保留「身份已存在则停止」保护。</p>
 *
 * <p><b>本类额外验证可空列</b>：正文中 {@code online_payment_cent} 等为 {@code null}，
 * 真实 Doris 读回后必须仍是 NULL，而不是被 JDBC 读成 0。</p>
 *
 * <p>未设置开关时整类跳过，不建立任何连接。</p>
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
class DorisMeituanOrderWriterAdapterIntegrationTest {

    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

    private static final String TASK_ID = "dorismeituan" + RUN_SUFFIX;
    private static final String ATTEMPT_ID = "attempt-meituan-1";
    private static final long FENCING_TOKEN = 73L;
    private static final long CLAIM_GENERATION = 1L;
    private static final String RAW_DIGEST = "c".repeat(64);

    /** 可空列全部为 null：验证真正 NULL 的写入与读回。 */
    private static final String OUTPUT = """
            {"output_type":"ODS_MEITUAN_ORDER_V1","rows":[{
              "callback_type":"441","order_id":"ORDER-MEITUAN-IT-001",
              "source_app_id":"10001","poi_code":"2000001","poi_name":null,
              "raw_status":"2","raw_pay_type":"2",
              "total_amount_yuan":"17.25","original_amount_yuan":"33.45","shipping_fee_yuan":"3.70",
              "online_payment_cent":null,"poi_receive_cent":null,
              "logistics_fee_cent":null,"platform_service_fee_cent":null,
              "item_count":"4",
              "order_created_at":"2026-12-06T06:43:23Z",
              "source_event_at":"2026-12-06T06:43:35Z",
              "source_updated_at":null,
              "input_ref":"ingestion-record/meituan-it-1/raw-payload","input_version":"v1",
              "input_content_type":"application/json",
              "raw_payload_sha256":"%s"}]}
            """.formatted(RAW_DIGEST);

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 美团订单集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            String withoutQuery = url.split("\\?", 2)[0];
            if (url.indexOf('@') >= 0 || !POC_JDBC_URL.equals(withoutQuery)) {
                throw new IllegalStateException("Doris 美团订单集成测试目标不是 data_platform_poc，已停止且未连接");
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
    private DorisMeituanOrderWriter meituanOrderWriter;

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

        // 身份已存在则停止：不覆盖历史证据。
        Integer existing = new JdbcTemplate(doris).queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.ods_meituan_order
                WHERE task_id = ? AND attempt_id = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID);
        assertThat(existing).isZero();

        // 生产装配方式：通过注册表分派，而不是直接调用 Writer。
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new OdsMeituanOrderOutputTypeWriter(meituanOrderWriter, mapper)));
        adapter = new DorisWorkerOutputWriterAdapter(
                legacyWriter,
                registry,
                registrations,
                new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), mapper),
                mapper);
        manifestPath = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
    }

    @Test
    @Order(1)
    void writesAndConfirmsOneRowWithNullsAndAllowsSameContentRetry() throws Exception {
        WorkerOutputWriter.OutputArtifact first = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        WorkerOutputWriter.OutputArtifact retry = adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, OUTPUT);

        assertThat(retry.manifestDigest()).isEqualTo(first.manifestDigest());
        assertThat(Files.readAllBytes(manifestPath)).isEqualTo(manifestBytes);

        DorisMeituanOrderWriter.ReadResult read = meituanOrderWriter.read(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        assertThat(read.present()).isTrue();
        assertThat(read.row()).isEqualTo(expectedRow());

        JsonNode member = mapper.readTree(manifestBytes).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("ods_meituan_order");
        assertThat(member.path("logicalObjectId").asText()).isEqualTo("ods-meituan-order");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-example-meituan-order-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/ods_meituan_order/"
                        + TASK_ID + "/" + ATTEMPT_ID + "/" + FENCING_TOKEN + "/" + CLAIM_GENERATION);
        assertThat(member.path("schemaDigest").asText()).isEqualTo(OdsMeituanOrderRow.schemaDigest());
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedRow().contentDigest());
        assertThat(member.path("rowCount").asLong()).isEqualTo(1);
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedRow().canonicalBytes().length);

        // 真实物理行证据：恰好一行，可空列在 Doris 中是 NULL 而不是 0。
        JdbcTemplate dorisJdbc = new JdbcTemplate(doris);
        List<java.math.BigDecimal> totals = dorisJdbc.queryForList("""
                SELECT total_amount_yuan FROM data_platform_poc.ods_meituan_order
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, java.math.BigDecimal.class, TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        assertThat(totals).hasSize(1);
        assertThat(totals.getFirst()).isEqualByComparingTo("17.25");

        Integer nullCents = dorisJdbc.queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.ods_meituan_order
                WHERE task_id = ? AND attempt_id = ?
                  AND online_payment_cent IS NULL AND poi_name IS NULL AND source_updated_at IS NULL
                """, Integer.class, TASK_ID, ATTEMPT_ID);
        assertThat(nullCents).isEqualTo(1);
    }

    @Test
    @Order(2)
    void rejectsDifferentContentForTheSameClaimWithoutOverwritingTheRow() {
        String changed = OUTPUT.replace("\"17.25\"", "\"99.99\"");
        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, changed))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThat(meituanOrderWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION).row())
                .isEqualTo(expectedRow());
    }

    @Test
    @Order(3)
    void doesNotTouchEitherPocTable() {
        // 隔离性证据：美团订单写入不得在两条 POC 表中产生任何同 Claim 身份的行。
        JdbcTemplate dorisJdbc = new JdbcTemplate(doris);
        assertThat(dorisJdbc.queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.ods_order_poc
                WHERE task_id = ? AND attempt_id = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID)).isZero();
        assertThat(dorisJdbc.queryForObject("""
                SELECT COUNT(*) FROM data_platform_poc.ods_payment_poc
                WHERE task_id = ? AND attempt_id = ?
                """, Integer.class, TASK_ID, ATTEMPT_ID)).isZero();
    }

    private static OdsMeituanOrderRow expectedRow() {
        return new OdsMeituanOrderRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "441", "ORDER-MEITUAN-IT-001", "10001", "2000001", null,
                "2", "2", "17.25", "33.45", "3.70",
                null, null, null, null, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", null,
                "ingestion-record/meituan-it-1/raw-payload", "v1", "application/json", RAW_DIGEST);
    }
}
