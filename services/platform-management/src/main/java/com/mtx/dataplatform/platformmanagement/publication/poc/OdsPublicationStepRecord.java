package com.mtx.dataplatform.platformmanagement.publication.poc;

public record OdsPublicationStepRecord(
        OdsPublicationOrchestrationStep step,
        boolean executed,
        String status,
        String detail,
        String relatedId
) {
}