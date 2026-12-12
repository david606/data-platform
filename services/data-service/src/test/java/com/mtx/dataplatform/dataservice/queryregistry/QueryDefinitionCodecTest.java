package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryDefinitionCodecTest {

    private final QueryDefinitionCodec codec = new QueryDefinitionCodec();
    private final QueryDefinitionDigestCalculator digest = new QueryDefinitionDigestCalculator();

    @Test
    void shouldRehydrateTheExactImmutableDefinitionFromCanonicalContent() {
        QueryDefinition definition = definition();
        var stored = stored(definition);

        assertThat(codec.decode(stored)).isEqualTo(definition);
    }

    @Test
    void shouldRejectCanonicalContentWhoseDigestDoesNotMatchTheRegistryRow() {
        QueryDefinition definition = definition();
        var original = stored(definition);
        var tampered = new QueryDefinitionRegistryRepository.StoredQueryDefinition(
                original.datasetId(), original.queryId(), original.queryVersion(), original.digestProfile(),
                original.queryDigest(), original.canonicalContent().replace("\"maxPageSize\":100", "\"maxPageSize\":101"),
                original.contractId(), original.contractVersion(), original.schemaVersion(), original.contractDigest(),
                original.status(), original.stateRevision(), original.registeredAt(), original.updatedAt(),
                original.publishedAt(), original.deprecatedAt(), original.retiredAt());

        assertThatThrownBy(() -> codec.decode(tampered))
                .isInstanceOf(QueryDefinitionCodec.QueryDefinitionDecodeException.class);
    }

    @Test
    void shouldRejectRegistryIdentityThatDiffersFromCanonicalContent() {
        QueryDefinition definition = definition();
        var original = stored(definition);
        var wrongIdentity = new QueryDefinitionRegistryRepository.StoredQueryDefinition(
                "another-dataset", original.queryId(), original.queryVersion(), original.digestProfile(),
                original.queryDigest(), original.canonicalContent(), original.contractId(), original.contractVersion(),
                original.schemaVersion(), original.contractDigest(), original.status(), original.stateRevision(),
                original.registeredAt(), original.updatedAt(), original.publishedAt(), original.deprecatedAt(),
                original.retiredAt());

        assertThatThrownBy(() -> codec.decode(wrongIdentity))
                .isInstanceOf(QueryDefinitionCodec.QueryDefinitionDecodeException.class)
                .hasMessageContaining("identity");
    }

    private QueryDefinitionRegistryRepository.StoredQueryDefinition stored(QueryDefinition definition) {
        var identity = definition.contractIdentity();
        return new QueryDefinitionRegistryRepository.StoredQueryDefinition(
                identity.datasetId(), definition.queryId(), definition.queryVersion(),
                QueryDefinitionDigestCalculator.PROFILE, digest.calculate(definition),
                digest.canonicalContent(definition), identity.contractId(), identity.contractVersion(),
                identity.schemaVersion(), identity.contractDigest(),
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 1,
                null, null, null, null, null);
    }

    private static QueryDefinition definition() {
        var identity = new DatasetReadContractIdentity(
                "dataset.orders", "orders-read", "v3", "schema-2", "a".repeat(64));
        return new QueryDefinition(
                "orders.search", "v1", identity, "orders",
                List.of("order.id", "order.total"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "status", FieldDefinition.LogicalType.STRING, false, 32, null)),
                List.of(
                        new QueryDefinition.FilterTemplate("by-status", "order.status",
                                QueryCapability.FilterOperator.EQUALS, "status"),
                        new QueryDefinition.FilterTemplate("without-customer", "order.customer",
                                QueryCapability.FilterOperator.IS_NULL, null)),
                List.of(new QueryDefinition.SortTemplate(
                        "by-total", "order.total", QueryDefinition.SortDirection.DESC)),
                new QueryDefinition.PagePolicy(25, 100),
                new QueryDefinition.ExecutionLimits(500, 2500, 2, 1));
    }
}
