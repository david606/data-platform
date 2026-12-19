package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that enabling the POC bootstrap property runs the real ApplicationRunner
 * and publishes the fixed read contract through the Registry on the test database.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.poc.bootstrap.enabled=true"
})
class PocDatasetReadModelBootstrapIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
        assertThat(jdbcTemplate.queryForList("""
                SELECT contract_digest FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """, String.class,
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

    @AfterEach
    void cleanPocBootstrapFixture() {
        var identity = PocReadModel.datasetReadContract().identity();
        for (var contract : java.util.List.of(
                PocReadModel.datasetReadContract(), PocReadModel.datasetReadContractV2())) {
            var item = contract.identity();
            jdbcTemplate.update("""
                    DELETE FROM dataset_read_contract_version
                    WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                    """,
                    item.datasetId(), item.contractId(), item.contractVersion(), item.schemaVersion());
        }
        jdbcTemplate.update("""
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
