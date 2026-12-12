package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Resolves readers from the deployment allow-list and immutable published routing identity.
 * Physical locators are never inspected and cannot select or configure a connection.
 */
@Component
public final class PhysicalReaderRegistry {
    private final Map<Route, RoutedPhysicalReader> readers;

    public PhysicalReaderRegistry(
            List<RoutedPhysicalReader> configuredReaders,
            StorageProfileProperties storageProfileProperties
    ) {
        Objects.requireNonNull(configuredReaders, "configuredReaders");
        Objects.requireNonNull(storageProfileProperties, "storageProfileProperties");

        Map<Route, Boolean> allowedRoutes = new LinkedHashMap<>();
        for (StorageProfileProperties.Profile profile : storageProfileProperties.getStorageProfiles()) {
            Objects.requireNonNull(profile, "storage profile");
            Route route = new Route(profile.storageEngine(), profile.storageProfileId());
            if (allowedRoutes.putIfAbsent(route, Boolean.TRUE) != null) {
                throw new IllegalStateException("Duplicate configured Storage Profile " + route);
            }
        }

        Map<Route, RoutedPhysicalReader> registered = new LinkedHashMap<>();
        for (RoutedPhysicalReader reader : configuredReaders) {
            Objects.requireNonNull(reader, "configured reader");
            Route route = new Route(reader.storageEngine(), reader.storageProfileId());
            if (!allowedRoutes.containsKey(route)) {
                throw new IllegalStateException("PhysicalReader is registered for an undeclared Storage Profile " + route);
            }
            if (registered.putIfAbsent(route, reader) != null) {
                throw new IllegalStateException("More than one PhysicalReader is registered for " + route);
            }
        }

        for (Route route : allowedRoutes.keySet()) {
            if (!registered.containsKey(route)) {
                throw new IllegalStateException("No PhysicalReader is registered for configured Storage Profile " + route);
            }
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
                throw new UnsupportedStorageRouteException("Storage Profile has no valid storageEngine");
            if (storageProfileId == null || !storageProfileId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
                throw new UnsupportedStorageRouteException("Storage Profile has no valid storageProfileId");
        }
    }

    public static class UnsupportedStorageRouteException extends IllegalStateException {
        public UnsupportedStorageRouteException(String message) { super(message); }
    }
}
