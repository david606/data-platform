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
 * 美团订单日订单量指标（ADS）成功结果的内部发布入口。
 * 只编排既有 WriteIntent / Manifest / Validation / Prepare / Publication。
 *
 * <p>仅供 Task Control 内部调用；不暴露到公共 Gateway 路由。目标数据集由服务端固定为
 * {@code dataset.example.ads-meituan-order-daily-metric}，请求体无法替换。</p>
 */
@RestController
@RequestMapping("/internal/meituan-ads-publications")
@ConditionalOnBean(MeituanAdsPublicationService.class)
public class MeituanAdsPublicationController {

    private final MeituanAdsPublicationService publicationService;

    public MeituanAdsPublicationController(MeituanAdsPublicationService publicationService) {
        this.publicationService = publicationService;
    }

    @PostMapping
    public MeituanAdsPublicationService.Result publish(@RequestBody MeituanAdsPublicationService.Command command) {
        return publicationService.publishSucceededTransform(command);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_MEITUAN_ADS_PUBLICATION", exception.getMessage()));
    }

    @ExceptionHandler(WriteIntentService.AcceptedExecutionResultNotFoundException.class)
    public ResponseEntity<ApiError> handleMissing(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("EXECUTION_RESULT_NOT_ACCEPTED", exception.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleState(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("MEITUAN_ADS_PUBLICATION_PRECONDITION_FAILED", exception.getMessage()));
    }

    public record ApiError(String code, String message) {
    }
}
