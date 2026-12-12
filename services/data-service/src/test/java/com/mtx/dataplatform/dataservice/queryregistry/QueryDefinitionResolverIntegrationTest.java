package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.time.Duration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies exact Query Definition execution resolution against the isolated MySQL registry. */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class QueryDefinitionResolverIntegrationTest {

    @Autowired
    private QueryDefinitionRegistryRepository repository;

    @Autowired
    private QueryDefinitionResolver resolver;

    @Test
    void shouldResolveOnlyTheExactPublishedVersionAndPreserveItsDefinition() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition v1 = definition(datasetId, "v1");
        QueryDefinition v2 = definition(datasetId, "v2");
        repository.register(v1);
        repository.register(v2);
        repository.transitionLifecycle(datasetId, v1.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);
        repository.transitionLifecycle(datasetId, v2.queryId(), "v2",
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);

        assertThat(resolver.resolveExact(datasetId, v1.queryId(), "v1", QueryExecutionDeadline.start(Duration.ofSeconds(5)))).isEqualTo(v1);
        assertThat(resolver.resolveExact(datasetId, v2.queryId(), "v2", QueryExecutionDeadline.start(Duration.ofSeconds(5)))).isEqualTo(v2);
        assertThatThrownBy(() -> resolver.resolveExact(datasetId, v1.queryId(), "latest", QueryExecutionDeadline.start(Duration.ofSeconds(5))))
                .isInstanceOf(QueryDefinitionResolver.QueryDefinitionNotFoundException.class);
    }

    @Test
    void shouldNotResolveDraftDefinitionsForExecution() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition draft = definition(datasetId, "v1");
        repository.register(draft);

        assertThatThrownBy(() -> resolver.resolveExact(datasetId, draft.queryId(), draft.queryVersion(), QueryExecutionDeadline.start(Duration.ofSeconds(5))))
                .isInstanceOf(QueryDefinitionResolver.QueryDefinitionNotExecutableException.class)
                .hasMessageContaining("DRAFT");
    }

    @Test
    void shouldKeepDeprecatedExactVersionsResolvableForExistingReferences() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition definition = definition(datasetId, "v1");
        repository.register(definition);
        repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);
        repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED, 1);

        assertThat(resolver.resolveExact(datasetId, definition.queryId(), "v1", QueryExecutionDeadline.start(Duration.ofSeconds(5)))).isEqualTo(definition);
    }

    private static QueryDefinition definition(String datasetId, String version) {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                datasetId, "orders-read", "contract-v1", "schema-v1", "a".repeat(64));
        return new QueryDefinition(
                "orders.search", version, identity, "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId", FieldDefinition.LogicalType.STRING, false, 64, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        "by-order", "field.order-id", QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(new QueryDefinition.SortTemplate(
                        "by-order-id", "field.order-id", QueryDefinition.SortDirection.ASC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 1));
    }
}
