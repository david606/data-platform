package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Resolves readers from immutable published routing identity; physical locators are never inspected. */
@Component
public final class PhysicalReaderRegistry {
    private final Map<Route, RoutedPhysicalReader> readers;

    public PhysicalReaderRegistry(List<RoutedPhysicalReader> configuredReaders) {
        Objects.requireNonNull(configuredReaders, "configuredReaders");
        Map<Route, RoutedPhysicalReader> registered = new LinkedHashMap<>();
        for (RoutedPhysicalReader reader : configuredReaders) {
            Objects.requireNonNull(reader, "configured reader");
            Route route = new Route(reader.storageEngine(), reader.storageProfileId());
            if (registered.putIfAbsent(route, reader) != null)
                throw new IllegalStateException("More than one PhysicalReader is registered for " + route);
        }
        this.readers = Map.copyOf(registered);
    }

    public PhysicalReader resolve(QueryPlanner.LogicalQueryPlan plan) {
        Objects.requireNonNull(plan, "plan");
        Route selected = null;
        for (QueryPlanner.PhysicalMember member : plan.members()) {
            Route route = new Route(member.storageEngine(), member.storageProfileId());
            if (selected == null) selected = route;
            else if (!selected.equals(route))
                throw new UnsupportedStorageRouteException("One query cannot span multiple storage routes");
        }
        if (selected == null) throw new UnsupportedStorageRouteException("Query plan has no physical members");
        RoutedPhysicalReader reader = readers.get(selected);
        if (reader == null) throw new UnsupportedStorageRouteException("No PhysicalReader is registered for " + selected);
        return reader;
    }

    private record Route(String storageEngine, String storageProfileId) {
        private Route {
            if (storageEngine == null || !storageEngine.matches("[A-Z][A-Z0-9_]{0,63}"))
                throw new UnsupportedStorageRouteException("Published member has no valid storageEngine");
            if (storageProfileId == null || !storageProfileId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
                throw new UnsupportedStorageRouteException("Published member has no valid storageProfileId");
        }
    }

    public static class UnsupportedStorageRouteException extends IllegalStateException {
        public UnsupportedStorageRouteException(String message) { super(message); }
    }
}
