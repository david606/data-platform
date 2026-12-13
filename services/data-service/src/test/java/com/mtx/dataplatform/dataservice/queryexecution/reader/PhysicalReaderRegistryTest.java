package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhysicalReaderRegistryTest {

    @Test
    void shouldResolveOnlyExactEngineAndDeclaredProfilePair() {
        RoutedPhysicalReader expected = reader("DORIS", "cluster-a");
        PhysicalReaderRegistry registry = registry(List.of(expected), profile("DORIS", "cluster-a"));
        assertThat(registry.resolve(plan(member("DORIS", "cluster-a")))).isSameAs(expected);
    }

    @Test
    void shouldRejectMissingRouteAndUnknownProfile() {
        PhysicalReaderRegistry registry = registry(List.of(reader("DORIS", "cluster-a")), profile("DORIS", "cluster-a"));
        assertThatThrownBy(() -> registry.resolve(plan(member(null, null))))
                .isInstanceOf(PhysicalReaderRegistry.UnsupportedStorageRouteException.class);
        assertThatThrownBy(() -> registry.resolve(plan(member("DORIS", "cluster-b"))))
                .isInstanceOf(PhysicalReaderRegistry.UnsupportedStorageRouteException.class);
    }

    @Test
    void shouldRejectMixedRoutesAndDuplicateReaderRegistrations() {
        PhysicalReaderRegistry registry = registry(List.of(reader("DORIS", "cluster-a")), profile("DORIS", "cluster-a"));
        assertThatThrownBy(() -> registry.resolve(plan(
                member("DORIS", "cluster-a"), member("DORIS", "cluster-b"))))
                .isInstanceOf(PhysicalReaderRegistry.UnsupportedStorageRouteException.class);
        assertThatThrownBy(() -> registry(List.of(
                reader("DORIS", "cluster-a"), reader("DORIS", "cluster-a")), profile("DORIS", "cluster-a")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("More than one");
    }

    @Test
    void shouldFailStartupWhenProfileHasNoReaderOrReaderIsNotAllowListed() {
        assertThatThrownBy(() -> registry(List.of(), profile("DORIS", "cluster-a")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No PhysicalReader");
        assertThatThrownBy(() -> registry(List.of(reader("DORIS", "cluster-a"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("undeclared Storage Profile");
    }

    @Test
    void shouldRejectDuplicateConfiguredProfiles() {
        assertThatThrownBy(() -> registry(
                List.of(reader("DORIS", "cluster-a")),
                profile("DORIS", "cluster-a"), profile("DORIS", "cluster-a")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate configured");
    }

    @Test
    void shouldAllowDeploymentWithNoStorageAdaptersConfigured() {
        assertThatCode(() -> registry(List.of())).doesNotThrowAnyException();
    }

    private static PhysicalReaderRegistry registry(List<RoutedPhysicalReader> readers,
                                                    StorageProfileProperties.Profile... profiles) {
        return new PhysicalReaderRegistry(readers, new StorageProfileProperties(List.of(profiles)));
    }

    private static StorageProfileProperties.Profile profile(String engine, String id) {
        return new StorageProfileProperties.Profile(engine, id);
    }

    private static RoutedPhysicalReader reader(String engine, String profile) {
        return new RoutedPhysicalReader() {
            @Override public String storageEngine() { return engine; }
            @Override public String storageProfileId() { return profile; }
            @Override
            public PhysicalReadResult read(QueryPlanner.LogicalQueryPlan plan, QueryExecutionDeadline deadline, QueryCancellationContext cancellationContext) {
                return new PhysicalReadResult(List.of(), 0);
            }
        };
    }

    private static QueryPlanner.PhysicalMember member(String engine, String profile) {
        return new QueryPlanner.PhysicalMember("part", "TABLE", "ignored://locator", "v1",
                "a".repeat(64), null, 0L, 0L, engine, profile);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember... members) {
        return new QueryPlanner.LogicalQueryPlan("query", "v1", "dataset", "version", "publication",
                1, "manifest-1", "a".repeat(64), "1",
                new DatasetReadContractIdentity("dataset", "dataset-read", "v1", "schema-v1", "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 2, 2),
                "orders", "orders_table", List.of(members),
                List.of(new QueryPlanner.FieldBinding("field.id", "id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }
}
