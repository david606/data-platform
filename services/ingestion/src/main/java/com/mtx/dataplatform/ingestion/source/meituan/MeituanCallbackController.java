package com.mtx.dataplatform.ingestion.source.meituan;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 美团外卖回调接入入口。
 *
 * <p><b>为什么单独一个 Controller</b>：现有 {@code IngestionEventController} 只接受
 * {@code application/json} 且要求调用方提供五个 {@code X-*} 头（内部契约）。美团回调是
 * {@code application/x-www-form-urlencoded}、无自定义头、需要 MD5 验签、并且必须返回
 * {@code {"data":"ok"}}。这些差异属于<b>外部协议适配</b>，不能塞进内部契约，否则会破坏
 * 既有调用方。</p>
 *
 * <p><b>路径设计</b>：官方把每类推送配置成独立回调 URL，因此路径段承载类型标识。
 * 本入口不注册在 Gateway 的 {@code /api/**} 白名单内——美团回调需要独立暴露，
 * 由部署层决定对外路径，避免与内部业务 API 混用同一条认证链路。</p>
 *
 * <p><b>不在此处做业务解析</b>：本类只负责接收原始字节、委派给
 * {@link MeituanCallbackService}、并按结果返回美团要求的 ACK。业务字段解析在 Service 内。</p>
 */
@RestController
@RequestMapping("/internal/ingestion/meituan")
public class MeituanCallbackController {

    private final MeituanCallbackService service;

    public MeituanCallbackController(MeituanCallbackService service) {
        this.service = service;
    }

    /**
     * 接收美团回调。
     *
     * <p>用 {@code byte[]} 接收而不是 {@code MultiValueMap}：必须拿到<b>原始字节</b>做留存与
     * SHA-256，框架级 form 绑定会丢失原始编码形态，也无法复算签名。</p>
     *
     * <p>始终返回 HTTP 200：美团只判定响应体的 {@code data} 字段。返回 4xx/5xx 会触发重试，
     * 而验签失败或报文非法时重试不会改变结果，只会放大流量。</p>
     */
    @PostMapping(path = "/callbacks/{notifyType}",
            consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> receive(
            @PathVariable String notifyType,
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestBody(required = false) byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            return ResponseEntity.status(HttpStatus.OK)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(MeituanCallbackService.ACK_FAIL);
        }
        MeituanCallbackService.CallbackResult result = service.handle(notifyType, contentType, rawBody);
        return ResponseEntity.status(HttpStatus.OK)
                .contentType(MediaType.APPLICATION_JSON)
                .body(result.ackBody());
    }
}
