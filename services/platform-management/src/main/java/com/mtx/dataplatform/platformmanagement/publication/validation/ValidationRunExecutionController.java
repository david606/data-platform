package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * <pre>
 * Validation Run 内部执行接口。
 * 用途：使用服务端固定的 POC Rule Set 启动验证，不接受调用方提交规则清单或验证结果。
 * 仅在 Manifest Registration 与物理输出验证适配器显式启用时装配。
 * 是否通过由已登记规则和真实物理验证器决定，接口本身不产生验证结论。
 * </pre>
 */
@RestController
@RequestMapping("/internal/write-intents/{writeIntentId}/validation")
@ConditionalOnProperty(prefix = "platform.publication.manifest-registration", name = "enabled", havingValue = "true")
public class ValidationRunExecutionController {
    private static final Duration DEFAULT_LEASE_DURATION = Duration.ofSeconds(30);
    private final ValidationRunExecutionCoordinator coordinator;

    public ValidationRunExecutionController(ValidationRunExecutionCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    @PostMapping
    public ValidationRunExecutionResponse execute(
            @PathVariable String writeIntentId,
            @RequestBody ExecuteValidationRequest request
    ) {
        var result = coordinator.execute(new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                writeIntentId,
                PocValidationRuleSetConfiguration.RULE_SET_ID,
                ruleSetVersion(request.ruleSetVersion()),
                DEFAULT_LEASE_DURATION,
                request.actorId(),
                request.correlationId()
        ));
        return new ValidationRunExecutionResponse(
                result.started().validationRunId(),
                result.started().writeIntentId(),
                result.completed().result(),
                result.completed().intentState()
        );
    }

    /** 仅允许服务端固定登记的 POC 规则集版本；缺省保持 /1，调用方不能指定任意版本。 */
    private static String ruleSetVersion(String requested) {
        if (requested == null) {
            return PocValidationRuleSetConfiguration.RULE_SET_VERSION;
        }
        return switch (requested) {
            case PocValidationRuleSetConfiguration.RULE_SET_VERSION,
                 PocValidationRuleSetConfiguration.RULE_SET_VERSION_V2 -> requested;
            default -> throw new IllegalArgumentException("ruleSetVersion must be one of 1, 2");
        };
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_VALIDATION_REQUEST", exception.getMessage()));
    }

    @ExceptionHandler({
            ValidationRunLifecycleService.WriteIntentNotFoundException.class,
            ValidationRunLifecycleService.RuleSetNotFoundException.class,
            ValidationRunLifecycleService.ManifestNotFoundException.class,
            ValidationRunLifecycleService.WriteIntentStateConflictException.class
    })
    public ResponseEntity<ApiError> handleConflict(RuntimeException exception) {
        HttpStatus status = exception instanceof ValidationRunLifecycleService.WriteIntentNotFoundException
                ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT;
        String code = exception instanceof ValidationRunLifecycleService.WriteIntentNotFoundException
                ? "WRITE_INTENT_NOT_FOUND"
                : exception instanceof ValidationRunLifecycleService.RuleSetNotFoundException
                ? "VALIDATION_RULE_SET_NOT_FOUND"
                : exception instanceof ValidationRunLifecycleService.ManifestNotFoundException
                ? "MANIFEST_NOT_FOUND" : "WRITE_INTENT_STATE_CONFLICT";
        return ResponseEntity.status(status).body(new ApiError(code, exception.getMessage()));
    }

    public record ExecuteValidationRequest(String actorId, String correlationId, String ruleSetVersion) {
        public ExecuteValidationRequest(String actorId, String correlationId) {
            this(actorId, correlationId, null);
        }
    }
    public record ValidationRunExecutionResponse(
            String validationRunId, String writeIntentId, String result,
            String intentState
    ) { }
    public record ApiError(String code, String message) { }
}
