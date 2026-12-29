package com.mtx.dataplatform.contracts;

import java.util.List;
import java.util.Objects;

/**
 * 一个 Dataset 下全部已成功发布版本的标识列表。
 *
 * <p>顺序为 {@code committed_at} 降序（最近发布在前）。不含未发布或 Manifest 不完整的版本。
 * 调用方必须再按 {@code datasetVersionId} 解析完整快照，不得把本列表当成可读成员集合。</p>
 */
public record PublishedDatasetVersionIdList(String datasetId, List<String> datasetVersionIds) {

    public PublishedDatasetVersionIdList {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        datasetVersionIds = List.copyOf(Objects.requireNonNull(datasetVersionIds, "datasetVersionIds"));
        for (String versionId : datasetVersionIds) {
            if (versionId == null || versionId.isBlank()) {
                throw new IllegalArgumentException("datasetVersionId must not be blank");
            }
        }
    }
}
