package com.mtx.dataplatform.platformmanagement.publication;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal command endpoint for committing a prepared Publication.
 * This controller is intentionally not registered in the public Gateway routes.
 */
@RestController
@RequestMapping("/internal/publications")
public class DatasetPublicationController {

    private final DatasetPublicationService publicationService;

    public DatasetPublicationController(DatasetPublicationService publicationService) {
        this.publicationService = publicationService;
    }

    @PostMapping("/{publicationId}/publish")
    public PublishResponse publish(@PathVariable String publicationId) {
        DatasetPublicationService.PublishResult result = publicationService.publish(publicationId);
        return new PublishResponse(
                result.publicationId(),
                result.datasetId(),
                result.datasetVersionId(),
                result.pointerRevision(),
                result.committedAt()
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleNotFoundOrInvalid(IllegalArgumentException exception) {
        HttpStatus status = "Publication not found".equals(exception.getMessage())
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(new ApiError("INVALID_PUBLICATION", exception.getMessage()));
    }

    @ExceptionHandler(DatasetPublicationService.PointerRevisionConflictException.class)
    public ResponseEntity<ApiError> handlePointerConflict(
            DatasetPublicationService.PointerRevisionConflictException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("POINTER_REVISION_CONFLICT", exception.getMessage()));
    }

    public record PublishResponse(
            String publicationId,
            String datasetId,
            String datasetVersionId,
            long pointerRevision,
            java.time.LocalDateTime committedAt
    ) {
    }

    public record ApiError(String code, String message) {
    }
}
