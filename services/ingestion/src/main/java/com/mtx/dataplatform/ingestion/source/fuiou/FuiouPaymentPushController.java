package com.mtx.dataplatform.ingestion.source.fuiou;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 富友支付推送入口，路径对齐旧系统 {@code POST /payment/store-push}。
 *
 * <p>独立于 {@link FuiouOrderPushController}。始终 HTTP 200。
 * 成功 {@code resultCode=000000}，失败 {@code resultCode=999999}（可重试）。</p>
 */
@RestController
public class FuiouPaymentPushController {

    private final FuiouPaymentCallbackService service;

    public FuiouPaymentPushController(FuiouPaymentCallbackService service) {
        this.service = service;
    }

    @PostMapping(path = "/payment/store-push", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> receive(
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestBody(required = false) byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            return ResponseEntity.status(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(FuiouCallbackService.ackJson(
                            FuiouCallbackService.RESULT_FAIL, "FUIOU_PAYLOAD_EMPTY"));
        }
        FuiouCallbackService.CallbackResult result = service.handle(contentType, rawBody);
        return ResponseEntity.status(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body(result.ackBody());
    }
}
