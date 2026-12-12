package com.mtx.dataplatform.platformmanagement.metadata;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Metadata Registry 的只读精确版本读取边界。
 *
 * <p>调用方必须提供完整身份（含语义 Digest）；此接口不提供 latest、默认版本或回退解析。
 * 历史读取使用 resolveExact，因此 DEPRECATED/RETIRED 版本仍可被已发布数据引用。</p>
 */
@RestController
@RequestMapping("/internal/datasets")
public class DatasetReadContractController {

    private final DatasetReadContractRegistryService registry;

    public DatasetReadContractController(DatasetReadContractRegistryService registry) {
        this.registry = registry;
    }

    @GetMapping("/{datasetId}/read-contract")
    public DatasetReadContract resolveExact(
            @PathVariable String datasetId,
            @RequestParam String contractId,
            @RequestParam String contractVersion,
            @RequestParam String schemaVersion,
            @RequestParam String contractDigest
    ) {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                datasetId, contractId, contractVersion, schemaVersion, contractDigest
        );
        return registry.resolveExact(identity);
    }

    @ExceptionHandler(DatasetReadContractRegistryService.ContractVersionNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("CONTRACT_VERSION_NOT_FOUND", exception.getMessage()));
    }

    @ExceptionHandler({
            DatasetReadContractRegistryService.ContractDigestMismatchException.class,
            DatasetReadContractRegistryService.ContractRegistryIntegrityException.class
    })
    public ResponseEntity<ApiError> handleIntegrityConflict(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("CONTRACT_IDENTITY_MISMATCH", exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalidIdentity(IllegalArgumentException exception) {
        return ResponseEntity.badRequest()
                .body(new ApiError("INVALID_CONTRACT_IDENTITY", exception.getMessage()));
    }

    public record ApiError(String code, String message) { }
}
