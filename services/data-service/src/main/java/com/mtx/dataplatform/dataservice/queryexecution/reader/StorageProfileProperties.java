package com.mtx.dataplatform.dataservice.queryexecution.reader;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Explicit allow-list of storage routes enabled in this Data Service deployment.
 *
 * <p>This is routing identity only. Connection endpoints and credentials belong to a
 * storage-specific adapter and must be supplied through its controlled secret/configuration
 * mechanism, never through a published Manifest or Dataset snapshot.</p>
 */
@ConfigurationProperties(prefix = "platform.data-service")
public class StorageProfileProperties {

    private List<Profile> storageProfiles = new ArrayList<>();

    public StorageProfileProperties() {
    }

    public StorageProfileProperties(List<Profile> storageProfiles) {
        setStorageProfiles(storageProfiles);
    }

    public List<Profile> getStorageProfiles() {
        return storageProfiles;
    }

    public void setStorageProfiles(List<Profile> storageProfiles) {
        this.storageProfiles = storageProfiles == null ? new ArrayList<>() : new ArrayList<>(storageProfiles);
    }

    public record Profile(String storageEngine, String storageProfileId) {
    }
}
