package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocReadModel;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 支付观察在真实 Doris 上的物理读取（查询链路）。
 *
 * <p>与 {@link DorisOdsPaymentPhysicalReaderTest}（Mock JDBC）严格区分：本类使用 Data Service 自己的
 * {@code dorisDataSource} 连接真实 {@code data_platform_poc.ods_payment_poc}，写入一行合成数据后
 * 按 Manifest 证据读取，验证「真实 Doris → Schema 核验 → Manifest 证据核验 → 统一过滤/分页」。</p>
 *
 * <p>数据依赖：本类自行插入唯一 Claim 身份的一行（不清理、不覆盖历史证据），因此不依赖其它测试
 * 的执行顺序。未设置 {@code DORIS_IT_ENABLED=true} 时整个类跳过，不创建任何连接。</p>
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
class DorisOdsPaymentPhysicalReaderIntegrationTest {

    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String RUN_SUFFIX = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 支付观察读取集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            String withoutQuery = url.split("\\?", 2)[0];
            if (url.indexOf('@') >= 0 || !POC_JDBC_URL.equals(withoutQuery)) {
                throw new IllegalStateException("Doris 支付观察读取集成测试目标不是 data_platform_poc，已停止且未连接");
            }
        }
    }

    @Test
    void readsOneRealPaymentRowVerifiedAgainstManifestEvidence() {
        OdsPaymentPocRow row = new OdsPaymentPocRow(
                "dorisodspaymentread" + RUN_SUFFIX, "attempt-payment-read-1", 81L, 1L,
                "ORDER-PAY-READ-001", "ONLINE", "45.60", "CNY",
                "ingestion-record/payment-read-1/raw-payload", "v1", "application/json",
                "c".repeat(64));

        withDoris(dataSource -> {
            // 先写入唯一 Claim 身份的一行，避免依赖其它测试的执行顺序。
            insertRow(dataSource, row);

            String locator = "doris://data_platform_poc/ods_payment_poc/"
                    + row.taskId() + "/" + row.attemptId() + "/" + row.fencingToken() + "/" + row.claimGeneration();
            QueryPlanner.PhysicalMember member = new QueryPlanner.PhysicalMember(
                    OdsPaymentPocRow.TABLE, "OBJECT", locator,
                    "sha256:" + row.contentDigest(), OdsPaymentPocRow.schemaDigest(), row.contentDigest(),
                    1L, (long) row.canonicalBytes().length,
                    "DORIS", OdsPaymentPocRow.STORAGE_PROFILE_ID);

            PhysicalReadResult result = new DorisOdsPaymentPhysicalReader(dataSource, Duration.ofSeconds(5))
                    .read(plan(member), QueryExecutionDeadline.start(Duration.ofSeconds(20)),
                            new QueryCancellationContext());

            assertThat(result.totalRows()).isEqualTo(1);
            assertThat(result.rows()).containsExactly(Map.of(
                    "field.order-id", "ORDER-PAY-READ-001",
                    "field.pay-type", "ONLINE",
                    // DECIMAL 列经 JDBC 读取为 BigDecimal，统一逻辑 Reader 会保留其值。
                    "field.amount", new java.math.BigDecimal("45.60"),
                    "field.currency", "CNY"));
        });
    }

    @Test
    void rejectsReadWhenManifestContentDigestDoesNotMatchTheRealRow() {
        OdsPaymentPocRow row = new OdsPaymentPocRow(
                "dorisodspaymentread" + RUN_SUFFIX + "b", "attempt-payment-read-2", 82L, 1L,
                "ORDER-PAY-READ-002", "CASH_ON_DELIVERY", "8.00", "CNY",
                "ingestion-record/payment-read-2/raw-payload", "v1", "application/json",
                "d".repeat(64));

        withDoris(dataSource -> {
            insertRow(dataSource, row);

            String locator = "doris://data_platform_poc/ods_payment_poc/"
                    + row.taskId() + "/" + row.attemptId() + "/" + row.fencingToken() + "/" + row.claimGeneration();
            QueryPlanner.PhysicalMember tampered = new QueryPlanner.PhysicalMember(
                    OdsPaymentPocRow.TABLE, "OBJECT", locator,
                    "sha256:" + row.contentDigest(), OdsPaymentPocRow.schemaDigest(), "0".repeat(64),
                    1L, (long) row.canonicalBytes().length,
                    "DORIS", OdsPaymentPocRow.STORAGE_PROFILE_ID);

            assertThatThrownBy(() -> new DorisOdsPaymentPhysicalReader(dataSource, Duration.ofSeconds(5))
                    .read(plan(tampered), QueryExecutionDeadline.start(Duration.ofSeconds(20)),
                            new QueryCancellationContext()))
                    .hasMessageContaining("DORIS_ODS_PAYMENT_CONTENT_DIGEST_MISMATCH");
        });
    }

    /** 用真实 Data Service Doris 配置构建连接池，执行断言后关闭。 */
    private void withDoris(Consumer<DataSource> assertions) {
        new ApplicationContextRunner()
                .withUserConfiguration(DorisDataSourceConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + System.getenv("DORIS_JDBC_URL"),
                        "platform.doris.datasource.username=" + System.getenv("DORIS_USERNAME"),
                        "platform.doris.datasource.password=" + System.getenv().getOrDefault("DORIS_PASSWORD", ""),
                        "platform.doris.datasource.connection-timeout=5000ms",
                        // DorisDataSourceConfiguration 依赖 Spring 的 DataSourceProperties；
                        // 提供一个不会被连接的元数据数据源占位，避免解析失败。
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/data_service_marker",
                        "spring.datasource.username=data_service_app",
                        "spring.datasource.password=unused",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "spring.datasource.hikari.connection-timeout=500")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    HikariDataSource dataSource = context.getBean("dorisDataSource", HikariDataSource.class);
                    try {
                        assertions.accept(dataSource);
                    } finally {
                        dataSource.close();
                    }
                });
    }

    private static void insertRow(DataSource dataSource, OdsPaymentPocRow row) {
        new org.springframework.jdbc.core.JdbcTemplate(dataSource).update("""
                INSERT INTO data_platform_poc.ods_payment_poc (
                    task_id, attempt_id, fencing_token, claim_generation,
                    order_id, pay_type, amount, currency,
                    input_ref, input_version, input_content_type, raw_payload_sha256
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.orderId(), row.payType(), row.amount(), row.currency(),
                row.inputRef(), row.inputVersion(), row.inputContentType(), row.rawPayloadSha256());
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                OdsPaymentPocReadModel.QUERY_ID, OdsPaymentPocReadModel.QUERY_VERSION,
                OdsPaymentPocReadModel.DATASET_ID, "version-" + RUN_SUFFIX, "publication-" + RUN_SUFFIX,
                1, "manifest-" + RUN_SUFFIX, "a".repeat(64), "2",
                OdsPaymentPocReadModel.datasetReadContract().identity(),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsPaymentPocRow.LOGICAL_OBJECT_ID, OdsPaymentPocRow.TABLE,
                List.of(member),
                List.of(
                        new QueryPlanner.FieldBinding(OdsPaymentPocReadModel.ORDER_ID_FIELD, "order_id"),
                        new QueryPlanner.FieldBinding(OdsPaymentPocReadModel.PAY_TYPE_FIELD, "pay_type"),
                        new QueryPlanner.FieldBinding(OdsPaymentPocReadModel.AMOUNT_FIELD, "amount"),
                        new QueryPlanner.FieldBinding(OdsPaymentPocReadModel.CURRENCY_FIELD, "currency")),
                List.of(), List.of(), Map.of(), 1, 10);
    }
}
