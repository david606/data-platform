package com.mtx.dataplatform.ingestion.source.taobao;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 淘宝闪购 217 回调接入入口。
 *
 * <p>旧系统路径是 {@code GET/POST /tb/acceptOrder}，正文为 JSON。本入口按同一协议接收
 * JSON，并返回淘宝 ACK：成功 {@code {"message":"ok"}}，验签失败
 * {@code {"message":"400"}}，其它失败 {@code {"message":"fail."}}。
 * 不套用美团 {@code {"data":"ok"}}。</p>
 *
 * <p>GET 仅用于连通性探测，与旧系统一致，直接返回成功 ACK。</p>
 */
@RestController
@RequestMapping("/internal/ingestion/taobao")
public class TaobaoCallbackController {

    private final TaobaoCallbackService service;

    public TaobaoCallbackController(TaobaoCallbackService service) {
        this.service = service;
    }

    @GetMapping(path = "/callbacks/order-effective", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> probe() {
        return ResponseEntity.status(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body(TaobaoCallbackService.ACK_OK);
    }

    /**
     * 用 {@code byte[]} 接收原始字节，保证验签与 SHA-256 基于未改写的请求体。
     *
     * <p>始终返回 HTTP 200：旧系统按响应体 {@code message} 判定结果。</p>
     */
    @PostMapping(path = "/callbacks/order-effective",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> receive(
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestBody(required = false) byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            return ResponseEntity.status(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(TaobaoCallbackService.ACK_FAIL);
        }
        TaobaoCallbackService.CallbackResult result = service.handle(contentType, rawBody);
        return ResponseEntity.status(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body(result.ackBody());
    }
}
