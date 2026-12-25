package com.mtx.dataplatform.dataservice.queryexecution.reader;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 本 Data Service 部署中显式启用的存储路由白名单。
 *
 * <p>这里只承载路由身份。连接地址与凭据属于具体的存储适配器，必须通过该适配器
 * 受控的密钥/配置机制提供，绝不能经由已发布的 Manifest 或 Dataset 快照传递。</p>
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
