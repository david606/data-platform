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
        jdbcTemplate.update("""
                DELETE FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """,
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion());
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
