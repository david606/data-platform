package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderReadModel;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryReadModel;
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
class OdsTaobaoRefundFoodQueryDatasetReadModelBootstrapIntegrationTest {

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
    void shouldRegisterAndPublishRefundContractV2WithoutChangingOrderHeader() {
        var refund = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract().identity();
        var orderHeader = DwdTaobaoShangouOrderHeaderReadModel.datasetReadContract().identity();

        assertThat(refund.contractVersion()).isEqualTo("v2");
        assertThat(refund.schemaVersion()).isEqualTo("ods-taobao-refund-food-query-v1");
        assertThat(statusOf(refund)).containsExactly("PUBLISHED");
        assertThat(digestOf(refund)).containsExactly(refund.contractDigest());
        assertThat(statusOf(orderHeader)).containsExactly("PUBLISHED");
        assertThat(digestOf(orderHeader)).containsExactly(orderHeader.contractDigest());
    }

    @Test
    @Order(2)
    void shouldBeIdempotentOnRepeatedRegistration() {
        var contract = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract();
        var first = contractRegistry.registerDraft(contract);
        var second = contractRegistry.registerDraft(contract);

        assertThat(first.created()).isFalse();
        assertThat(second.created()).isFalse();
        assertThat(contractRegistry.publish(contract.identity()).status())
                .isEqualTo(DatasetReadContract.Status.PUBLISHED);
        assertThat(digestOf(contract.identity())).containsExactly(contract.identity().contractDigest());
    }

    @Test
    @Order(3)
    void shouldRejectConflictingDigestForSameIdentityWithoutOverwriting() {
        var original = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract();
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
                new DatasetReadContract.CompatibilityDeclaration(
                        "STRICT", "conflicting compatibility statement"));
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
                .isInstanceOf(DatasetReadContractRegistryService.ContractVersionConflictException.class)
                .hasMessageContaining("example.taobao-refund-food-query/v2");
        assertThat(digestOf(original.identity())).containsExactly(original.identity().contractDigest());
    }

    private java.util.List<String> statusOf(DatasetReadContractIdentity identity) {
        return jdbcTemplate.queryForList("""
                SELECT status
                FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """, String.class,
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion());
    }

    private java.util.List<String> digestOf(DatasetReadContractIdentity identity) {
        return jdbcTemplate.query("""
                SELECT LOWER(HEX(contract_digest))
                FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """,
                (rs, rowNum) -> rs.getString(1),
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion());
    }

    @AfterAll
    static void cleanRefundBootstrapFixture() {
        if (staticJdbcTemplate == null) {
            return;
        }
        var identity = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract().identity();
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
