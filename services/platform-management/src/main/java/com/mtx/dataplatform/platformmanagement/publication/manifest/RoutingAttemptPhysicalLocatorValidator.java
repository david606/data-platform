package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 在保留本地文件定位规则的同时，接受身份完整的 doris:// 定位符。
 * 未知 scheme 仍交给本地规则拒绝，不会把 doris:// 交给本地文件校验。
 */
@Component
@Primary
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class RoutingAttemptPhysicalLocatorValidator implements AttemptPhysicalLocatorValidator {

    private final LocalFileOutputManifestStore localFileStore;

    public RoutingAttemptPhysicalLocatorValidator(LocalFileOutputManifestStore localFileStore) {
        this.localFileStore = localFileStore;
    }

    @Override
    public boolean isAllowedForAttempt(
            String physicalLocator,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    ) {
        if (physicalLocator != null && physicalLocator.startsWith("doris://")) {
            return DorisPhysicalLocators.allowedForAttempt(
                    physicalLocator, taskId, attemptId, fencingToken, claimGeneration
            );
        }
        return localFileStore.isAllowedForAttempt(
                physicalLocator, taskId, attemptId, fencingToken, claimGeneration
        );
    }
}
