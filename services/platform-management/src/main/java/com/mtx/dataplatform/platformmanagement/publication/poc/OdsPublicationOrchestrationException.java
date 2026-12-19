package com.mtx.dataplatform.platformmanagement.publication.poc;

public final class OdsPublicationOrchestrationException extends RuntimeException {

    private final OdsPublicationOrchestrationStep step;
    private final OdsPublicationFailureType failureType;

    public OdsPublicationOrchestrationException(
            OdsPublicationOrchestrationStep step,
            OdsPublicationFailureType failureType,
            String message
    ) {
        super(message);
        this.step = step;
        this.failureType = failureType;
    }

    public OdsPublicationOrchestrationException(
            OdsPublicationOrchestrationStep step,
            OdsPublicationFailureType failureType,
            String message,
            Throwable cause
    ) {
        super(message, cause);
        this.step = step;
        this.failureType = failureType;
    }

    public OdsPublicationOrchestrationStep step() {
        return step;
    }

    public OdsPublicationFailureType failureType() {
        return failureType;
    }
}