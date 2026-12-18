package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.poc.bootstrap.enabled=true"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OdsOrderPocDatasetReadModelBootstrapIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DatasetReadContractRegistryService contractRegistry;

    private static JdbcTemplate staticJdbcTemplate;

    @Autowired
    void captureJdbcTemplate(JdbcTemplate jdbcTemplate) {
        staticJdbcTemplate = jdbcTemplate;
    }

    @Test
    @Order(1)
    void shouldRegisterAndPublishOdsOrderContractAndKeepWorkerOutputContract() {
        var odsIdentity = OdsOrderPocReadModel.datasetReadContract().identity();
        var workerIdentity = PocReadModel.datasetReadContract().identity();

        assertThat(odsIdentity.datasetId()).isEqualTo(OdsOrderPocReadModel.DATASET_ID);
        assertThat(workerIdentity.datasetId()).isEqualTo(PocReadModel.DATASET_ID);
        assertThat(odsIdentity.datasetId()).isNotEqualTo(workerIdentity.datasetId());
        assertThat(statusOf(odsIdentity)).containsExactly("PUBLISHED");
        assertThat(statusOf(workerIdentity)).containsExactly("PUBLISHED");
    }

    @Test
    @Order(2)
    void shouldBeIdempotentOnRepeatedRegistration() {
        var contract = OdsOrderPocReadModel.datasetReadContract();
        var first = contractRegistry.registerDraft(contract);
        var second = contractRegistry.registerDraft(contract);

        assertThat(first.created()).isFalse();
        assertThat(second.created()).isFalse();
        assertThat(contractRegistry.publish(contract.identity()).status())
                .isEqualTo(DatasetReadContract.Status.PUBLISHED);
    }

    @Test
    @Order(3)
    void shouldRejectConflictingDigestForSameIdentity() {
        var original = OdsOrderPocReadModel.datasetReadContract();
        contractRegistry.registerDraft(original);

        DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
                original.identity().datasetId(),
                original.identity().contractId(),
                original.identity().contractVersion(),
                original.identity().schemaVersion(),
                "0".repeat(64));
        DatasetReadContract draft = new DatasetReadContract(
                placeholder,
                DatasetReadContract.Status.DRAFT,
                original.digestProfile(),
                original.logicalObjects(),
                original.queryCapabilities(),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "conflicting compatibility statement"));
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        DatasetReadContract conflicting = new DatasetReadContract(
                new DatasetReadContractIdentity(
                        placeholder.datasetId(),
                        placeholder.contractId(),
                        placeholder.contractVersion(),
                        placeholder.schemaVersion(),
                        digest),
                DatasetReadContract.Status.DRAFT,
                draft.digestProfile(),
                draft.logicalObjects(),
                draft.queryCapabilities(),
                draft.compatibility());

        assertThatThrownBy(() -> contractRegistry.registerDraft(conflicting))
                .isInstanceOf(DatasetReadContractRegistryService.ContractVersionConflictException.class);
    }

    private java.util.List<String> statusOf(DatasetReadContractIdentity identity) {
        return jdbcTemplate.queryForList("""
                SELECT status
                FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """, String.class,
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion());
    }

    @AfterAll
    static void cleanOdsBootstrapFixture() {
        if (staticJdbcTemplate == null) {
            return;
        }
        var identity = OdsOrderPocReadModel.datasetReadContract().identity();
        staticJdbcTemplate.update("""
                DELETE FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """,
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion());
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