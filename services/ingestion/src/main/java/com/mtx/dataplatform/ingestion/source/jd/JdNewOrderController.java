package com.mtx.dataplatform.ingestion.source.jd;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 京东秒送回调入口，路径对齐旧系统 {@code POST /jd/djsw/{messageType}}。
 *
 * <p>本切片只把 {@code newOrder} 送入观察级 ODS。其它消息类型明确拒绝（{@code code=-10000}），
 * 不得写入 ingestion_record，也不得进入订单 ODS。始终 HTTP 200，按响应体 {@code code/msg/data}
 * 判定。用 {@code byte[]} 接收原始 Form 字节。</p>
 */
@RestController
public class JdNewOrderController {

    private final JdCallbackService service;

    public JdNewOrderController(JdCallbackService service) {
        this.service = service;
    }

    @PostMapping(path = "/jd/djsw/newOrder",
            consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> receiveNewOrder(
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestBody(required = false) byte[] rawBody) {
        return respond(service.handle(JdNewOrderParser.MESSAGE_TYPE, contentType, rawBody));
    }

    @PostMapping(path = "/jd/djsw/{messageType}",
            consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> receiveOther(
            @PathVariable String messageType,
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestBody(required = false) byte[] rawBody) {
        if (JdNewOrderParser.MESSAGE_TYPE.equals(messageType)) {
            return receiveNewOrder(contentType, rawBody);
        }
        return respond(service.handleUnsupported(messageType, contentType, rawBody));
    }

    private static ResponseEntity<String> respond(JdCallbackService.CallbackResult result) {
        return ResponseEntity.status(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body(result.ackBody());
    }
}
