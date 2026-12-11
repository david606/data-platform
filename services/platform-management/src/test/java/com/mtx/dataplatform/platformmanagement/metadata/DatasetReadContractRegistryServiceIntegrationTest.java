package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies immutable Contract registration, exact historical resolution and lifecycle-gated new binding on MySQL. */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class DatasetReadContractRegistryServiceIntegrationTest {

    @Autowired
    private DatasetReadContractRegistryService registry;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String datasetId;

    @AfterEach
    void cleanFixtures() {
        if (datasetId == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM dataset_read_contract_version WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_read_contract WHERE dataset_id = ?", datasetId);
    }

    @Test
    void shouldRegisterImmutableVersionResolveExactlyAndEnforceLifecycleForNewBinding() {
        DatasetReadContract draft = contract("orderNumber");
        datasetId = draft.identity().datasetId();

        var first = registry.registerDraft(draft);
        var retry = registry.registerDraft(draft);
        assertThat(first.created()).isTrue();
        assertThat(retry.created()).isFalse();
        assertThat(retry.identity()).isEqualTo(first.identity());

        assertThat(registry.resolveExact(draft.identity()).status()).isEqualTo(DatasetReadContract.Status.DRAFT);
        assertThatThrownBy(() -> registry.resolveForBinding(draft.identity()))
                .isInstanceOf(DatasetReadContractRegistryService.ContractNotAvailableForBindingException.class);

        DatasetReadContract published = registry.publish(draft.identity());
        assertThat(published.status()).isEqualTo(DatasetReadContract.Status.PUBLISHED);
        assertThat(registry.resolveForBinding(draft.identity())).isEqualTo(published);

        DatasetReadContract deprecated = registry.deprecate(draft.identity());
        assertThat(deprecated.status()).isEqualTo(DatasetReadContract.Status.DEPRECATED);
        assertThat(registry.resolveExact(draft.identity())).isEqualTo(deprecated);
        assertThatThrownBy(() -> registry.resolveForBinding(draft.identity()))
                .isInstanceOf(DatasetReadContractRegistryService.ContractNotAvailableForBindingException.class);

        DatasetReadContract retired = registry.retire(draft.identity());
        assertThat(retired.status()).isEqualTo(DatasetReadContract.Status.RETIRED);
        assertThat(registry.resolveExact(draft.identity())).isEqualTo(retired);
    }

    @Test
    void shouldRejectDifferentContentForAnAlreadyRegisteredVersionAndRejectWrongDigest() {
        DatasetReadContract original = contract("orderNumber");
        datasetId = original.identity().datasetId();
        registry.registerDraft(original);

        DatasetReadContract changed = contractWithIdentity(
                original.identity().datasetId(), original.identity().contractId(),
                original.identity().contractVersion(), original.identity().schemaVersion(), "changedOrderNumber"
        );
        assertThatThrownBy(() -> registry.registerDraft(changed))
                .isInstanceOf(DatasetReadContractRegistryService.ContractVersionConflictException.class);

        DatasetReadContractIdentity wrongDigest = new DatasetReadContractIdentity(
                original.identity().datasetId(), original.identity().contractId(),
                original.identity().contractVersion(), original.identity().schemaVersion(), "f".repeat(64)
        );
        assertThatThrownBy(() -> registry.resolveExact(wrongDigest))
                .isInstanceOf(DatasetReadContractRegistryService.ContractDigestMismatchException.class);
    }

    private DatasetReadContract contract(String fieldName) {
        String id = "contract-" + UUID.randomUUID().toString().replace("-", "");
        return contractWithIdentity("dataset-" + UUID.randomUUID().toString().replace("-", ""),
                id, "v1", "schema-v1", fieldName);
    }

    private DatasetReadContract contractWithIdentity(
            String dataset, String contractId, String contractVersion, String schemaVersion, String fieldName
    ) {
        var field = new FieldDefinition("field.order-id", fieldName,
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", "b".repeat(64), Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, Set.of(QueryCapability.FilterOperator.EQUALS))));
        var compatibility = new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1");
        var placeholder = new DatasetReadContractIdentity(dataset, contractId, contractVersion, schemaVersion, "0".repeat(64));
        DatasetReadContract draft = new DatasetReadContract(placeholder, DatasetReadContract.Status.DRAFT,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability), compatibility);
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        return new DatasetReadContract(
                new DatasetReadContractIdentity(dataset, contractId, contractVersion, schemaVersion, digest),
                DatasetReadContract.Status.DRAFT, draft.digestProfile(), draft.logicalObjects(),
                draft.queryCapabilities(), draft.compatibility()
        );
    }
}
