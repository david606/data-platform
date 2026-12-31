package com.mtx.dataplatform.platformmanagement.publication;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 美团 DWD 成功结果的内部发布入口。只编排既有 WriteIntent / Validation / Publication。
 */
@RestController
@RequestMapping("/internal/meituan-dwd-publications")
@ConditionalOnBean(MeituanDwdPublicationService.class)
public class MeituanDwdPublicationController {

    private final MeituanDwdPublicationService publicationService;

    public MeituanDwdPublicationController(MeituanDwdPublicationService publicationService) {
        this.publicationService = publicationService;
    }

    @PostMapping
    public MeituanDwdPublicationService.Result publish(@RequestBody MeituanDwdPublicationService.Command command) {
        return publicationService.publishSucceededTransform(command);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_MEITUAN_DWD_PUBLICATION", exception.getMessage()));
    }

    @ExceptionHandler(WriteIntentService.AcceptedExecutionResultNotFoundException.class)
    public ResponseEntity<ApiError> handleMissing(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("EXECUTION_RESULT_NOT_ACCEPTED", exception.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleState(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("MEITUAN_DWD_PUBLICATION_PRECONDITION_FAILED", exception.getMessage()));
    }

    public record ApiError(String code, String message) {
    }
}
