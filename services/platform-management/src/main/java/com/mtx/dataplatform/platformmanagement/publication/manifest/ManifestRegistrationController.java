package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Output Manifest 内部登记接口
 * 用途：接收 Worker 输出清单的受控引用和摘要，委托登记服务完成预检及原子持久化。
 * 1. 客户端只提交固定引用和摘要，不允许直接提交物理对象成员明细。
 * 2. Manifest 正文必须由 Publication Control 通过受控 Resolver 读取。
 * 3. 接口只完成 OUTPUT_REGISTERED，不触发 Validation 或 Publication。
 * 4. 仅在 Manifest 注册能力显式启用且真实适配器可用时装配。
 * </pre>
 */
@RestController
@RequestMapping("/internal/write-intents/{writeIntentId}/manifest")
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public class ManifestRegistrationController {

    private final ManifestRegistrationService registrationService;

    public ManifestRegistrationController(ManifestRegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    /**
     * <pre>
     * 登记 Write Intent 的 Output Manifest
     * 用途：把 HTTP 请求映射为 Manifest 登记命令，正文由服务端从固定受控引用读取。
     * </pre>
     */
    @PostMapping
    public ManifestRegistrationResponse register(
            @PathVariable String writeIntentId,
            @RequestBody RegisterManifestRequest request
    ) {
        ManifestRegistrationService.ManifestRegistrationResult result = registrationService.register(
                new ManifestRegistrationService.RegisterManifestCommand(
                        writeIntentId, request.manifestRef(), request.manifestDigest(), request.actorId()
                )
        );
        return new ManifestRegistrationResponse(
                result.writeIntentId(),
                result.manifestId(),
                result.manifestRef(),
                result.manifestDigest(),
                result.manifestSchemaVersion(),
                result.memberCount(),
                result.status(),
                result.registeredAt(),
                result.storageObjectVersion()
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_MANIFEST_REGISTRATION", exception.getMessage()));
    }

    @ExceptionHandler(ManifestRegistrationService.WriteIntentNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiError("WRITE_INTENT_NOT_FOUND", exception.getMessage()));
    }

    @ExceptionHandler(OutputManifestResolver.ManifestNotFoundException.class)
    public ResponseEntity<ApiError> handleManifestNotFound(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiError("MANIFEST_NOT_FOUND", exception.getMessage()));
    }

    @ExceptionHandler(OutputManifestResolver.ManifestReferenceInvalidException.class)
    public ResponseEntity<ApiError> handleInvalidManifestReference(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("MANIFEST_REFERENCE_INVALID", exception.getMessage()));
    }

    @ExceptionHandler(OutputManifestResolver.ManifestReadException.class)
    public ResponseEntity<ApiError> handleManifestReadFailure(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError("MANIFEST_STORAGE_UNAVAILABLE", exception.getMessage()));
    }

    @ExceptionHandler(ManifestRegistrationService.TaskControlUnavailableException.class)
    public ResponseEntity<ApiError> handleTaskControlUnavailable(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError("TASK_CONTROL_UNAVAILABLE", exception.getMessage()));
    }

    @ExceptionHandler({
            ManifestRegistrationService.ManifestReferenceMismatchException.class,
            ManifestRegistrationService.AcceptedExecutionResultNotFoundException.class,
            ManifestRegistrationService.AcceptedExecutionResultMismatchException.class,
            ManifestRegistrationService.ExecutionResultNotSucceededException.class,
            ManifestRegistrationService.ManifestDigestMismatchException.class,
            ManifestRegistrationService.ManifestImmutableConflictException.class,
            ManifestRegistrationService.WriteIntentChangedException.class,
            ManifestRegistrationService.WriteIntentStateConflictException.class,
            OutputManifestParser.OutputManifestParseException.class
    })
    public ResponseEntity<ApiError> handleConflict(RuntimeException exception) {
        String code = exception instanceof ManifestRegistrationService.ManifestDigestMismatchException
                ? "MANIFEST_DIGEST_MISMATCH"
                : exception instanceof ManifestRegistrationService.ManifestImmutableConflictException
                ? "MANIFEST_IMMUTABLE_CONFLICT"
                : exception instanceof ManifestRegistrationService.ManifestReferenceMismatchException
                ? "MANIFEST_REFERENCE_MISMATCH"
                : exception instanceof ManifestRegistrationService.AcceptedExecutionResultNotFoundException
                ? "EXECUTION_RESULT_NOT_ACCEPTED"
                : exception instanceof ManifestRegistrationService.AcceptedExecutionResultMismatchException
                ? "ACCEPTED_RESULT_MISMATCH"
                : exception instanceof ManifestRegistrationService.ExecutionResultNotSucceededException
                ? "EXECUTION_RESULT_NOT_SUCCEEDED"
                : exception instanceof ManifestRegistrationService.WriteIntentStateConflictException
                ? "WRITE_INTENT_STATE_CONFLICT"
                : exception instanceof ManifestRegistrationService.WriteIntentChangedException
                ? "WRITE_INTENT_CHANGED"
                : exception instanceof OutputManifestParser.OutputManifestIdentityMismatchException
                ? "MANIFEST_IDENTITY_MISMATCH"
                : exception instanceof OutputManifestParser.OutputManifestParseException
                ? "MANIFEST_INVALID"
                : "MANIFEST_REGISTRATION_CONFLICT";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError(code, exception.getMessage()));
    }

    public record RegisterManifestRequest(String manifestRef, String manifestDigest, String actorId) { }

    public record ManifestRegistrationResponse(
            String writeIntentId,
            String manifestId,
            String manifestRef,
            String manifestDigest,
            String manifestSchemaVersion,
            int memberCount,
            String status,
            java.time.LocalDateTime registeredAt,
            String storageObjectVersion
    ) { }

    public record ApiError(String code, String message) { }
}
