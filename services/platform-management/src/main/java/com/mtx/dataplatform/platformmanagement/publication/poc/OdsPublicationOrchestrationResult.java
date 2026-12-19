package com.mtx.dataplatform.platformmanagement.publication.poc;

import java.util.List;

public record OdsPublicationOrchestrationResult(
        boolean executed,
        String writeIntentId,
        String manifestId,
        String validationRunId,
        String publicationId,
        String odsDatasetVersionId,
        long odsPointerRevision,
        long workerPointerRevisionBefore,
        long workerPointerRevisionAfter,
        List<OdsPublicationStepRecord> steps
) {
}