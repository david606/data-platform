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
 * Verifies that enabling the POC bootstrap property runs the real ApplicationRunner
 * and publishes the fixed read contract through the Registry on the test database.
 *
 * <p>Bootstrap publishes v1/v2 once when the Spring context starts. Those rows are
 * class-scoped baseline data: each test method only reads them, so cleanup must
 * wait until the class finishes. Deleting them in {@code @AfterEach} would make
 * later methods observe an empty result even though startup publication succeeded.
 *
 * <p>The same cached context is reused by other bootstrap tests. Closing it after
 * this class forces the next class to run ApplicationRunner again after cleanup.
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
