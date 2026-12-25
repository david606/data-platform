package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证启用 POC bootstrap 属性后，会运行真实的 ApplicationRunner，
 * 并在测试数据库上通过注册表发布固定的读取契约。
 *
 * <p>Bootstrap 在 Spring 上下文启动时只发布一次 v1/v2。这些行是类级别的基线数据：
 * 每个测试方法只读取它们，因此清理必须等到整个类结束。若在 {@code @AfterEach}
 * 中删除，后续方法就会观察到空结果，尽管启动期的发布其实已经成功。
 *
 * <p>同一个被缓存的上下文还会被其他 bootstrap 测试复用。若在本类结束时关闭它，
 * 就会迫使下一个类在清理之后重新运行一次 ApplicationRunner。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.poc.bootstrap.enabled=true"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PocDatasetReadModelBootstrapIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static JdbcTemplate staticJdbcTemplate;

    @Autowired
    void captureJdbcTemplate(JdbcTemplate jdbcTemplate) {
        staticJdbcTemplate = jdbcTemplate;
    }

    @Test
    void shouldAlsoPublishTheWorkerOutputV2ContractBesideTheUnchangedV1() {
        var v1 = PocReadModel.datasetReadContract().identity();
        var v2 = PocReadModel.datasetReadContractV2().identity();

        assertThat(v2.datasetId()).isEqualTo(v1.datasetId());
        assertThat(v2.contractId()).isEqualTo(v1.contractId());
        assertThat(v2.contractVersion()).isEqualTo("v2");
        assertThat(v2.schemaVersion()).isEqualTo("worker-output-v2");
        assertThat(jdbcTemplate.queryForList("""
                SELECT status FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """, String.class,
                v2.datasetId(), v2.contractId(), v2.contractVersion(), v2.schemaVersion()))
                .containsExactly("PUBLISHED");
        assertThat(jdbcTemplate.query("""
                SELECT contract_digest FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """,
                (rs, rowNum) -> HexFormat.of().formatHex(rs.getBytes("contract_digest")),
                v1.datasetId(), v1.contractId(), v1.contractVersion(), v1.schemaVersion()))
                .containsExactly(new com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator()
                        .calculate(PocReadModel.datasetReadContract()));
    }

    @Test
    void shouldRegisterAndPublishPocDatasetReadContractDuringApplicationStartup() {
        var identity = PocReadModel.datasetReadContract().identity();

        var statuses = jdbcTemplate.queryForList("""
                SELECT status
                FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """, String.class,
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion());

        assertThat(statuses).containsExactly("PUBLISHED");
    }

    @AfterAll
    static void cleanPocBootstrapFixture() {
        if (staticJdbcTemplate == null) {
            return;
        }
        var identity = PocReadModel.datasetReadContract().identity();
        for (var contract : java.util.List.of(
                PocReadModel.datasetReadContract(), PocReadModel.datasetReadContractV2())) {
            var item = contract.identity();
            staticJdbcTemplate.update("""
                    DELETE FROM dataset_read_contract_version
                    WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                    """,
                    item.datasetId(), item.contractId(), item.contractVersion(), item.schemaVersion());
        }
        staticJdbcTemplate.update("""
                DELETE FROM dataset_read_contract
                WHERE dataset_id = ? AND contract_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM dataset_read_contract_version
                      WHERE dataset_id = ? AND contract_id = ?
                  )
                """,
                identity.datasetId(), identity.contractId(), identity.datasetId(), identity.contractId());
    }
}
