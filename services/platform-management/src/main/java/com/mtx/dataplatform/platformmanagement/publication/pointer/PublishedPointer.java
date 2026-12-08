package com.mtx.dataplatform.platformmanagement.publication.pointer;

import java.time.LocalDateTime;

public record PublishedPointer(
        String datasetId,
        String currentDatasetVersionId,
        String currentPublicationId,
        long pointerRevision,
        LocalDateTime updatedAt
) {
}
