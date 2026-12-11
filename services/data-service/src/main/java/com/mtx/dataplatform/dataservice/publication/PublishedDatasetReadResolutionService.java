package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * <pre>
 * Data Service 已发布版本解析服务
 * 用途：在任何物理查询之前获取 Publication Control 固定的 Dataset Version 和 Manifest 成员。
 * 当前阶段只建立可信读取解析边界；真实 Doris Reader/Query Adapter 后续接入该快照。
 * </pre>
 */
@Service
public class PublishedDatasetReadResolutionService {

    private final PlatformManagementPublishedDatasetClient client;

    public PublishedDatasetReadResolutionService(PlatformManagementPublishedDatasetClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    public PublishedDatasetSnapshot resolve(String datasetId) {
        return client.findPublished(datasetId)
                .orElseThrow(() -> new DatasetNotPublishedException(datasetId));
    }

    public static class DatasetNotPublishedException extends RuntimeException {
        public DatasetNotPublishedException(String datasetId) {
            super("Dataset has no published version: " + datasetId);
        }
    }
}
