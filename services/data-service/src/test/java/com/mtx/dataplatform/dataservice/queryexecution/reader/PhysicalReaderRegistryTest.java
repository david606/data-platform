package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

class PhysicalReaderRegistryTest {

    @Test
    void shouldResolveOnlyExactEngineAndProfilePair() {
        RoutedPhysicalReader expected = reader("DORIS", "cluster-a");
        PhysicalReaderRegistry registry = new PhysicalReaderRegistry(List.of(expected));
        assertThat(registry.resolve(plan(member("DORIS", "cluster-a")))).isSameAs(expected);
    }

    @Test
    void shouldRejectMissingRouteAndUnknownProfile() {
        PhysicalReaderRegistry registry = new PhysicalReaderRegistry(List.of(reader("DORIS", "cluster-a")));
        assertThatThrownBy(() -> registry.resolve(plan(member(null, null))))
                .isInstanceOf(PhysicalReaderRegistry.UnsupportedStorageRouteException.class);
        assertThatThrownBy(() -> registry.resolve(plan(member("DORIS", "cluster-b"))))
                .isInstanceOf(PhysicalReaderRegistry.UnsupportedStorageRouteException.class);
    }

    @Test
    void shouldRejectMixedRoutesAndDuplicateRegistrations() {
        PhysicalReaderRegistry registry = new PhysicalReaderRegistry(List.of(reader("DORIS", "cluster-a")));
        assertThatThrownBy(() -> registry.resolve(plan(
                member("DORIS", "cluster-a"), member("DORIS", "cluster-b"))))
                .isInstanceOf(PhysicalReaderRegistry.UnsupportedStorageRouteException.class);
        assertThatThrownBy(() -> new PhysicalReaderRegistry(List.of(
                reader("DORIS", "cluster-a"), reader("DORIS", "cluster-a"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("More than one");
    }

    private static RoutedPhysicalReader reader(String engine, String profile) {
        return new RoutedPhysicalReader() {
            @Override public String storageEngine() { return engine; }
            @Override public String storageProfileId() { return profile; }
            @Override public PhysicalReadResult read(QueryPlanner.LogicalQueryPlan plan) {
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
                1, "orders", "orders_table", List.of(members),
                List.of(new QueryPlanner.FieldBinding("field.id", "id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }
}
