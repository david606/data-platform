package com.mtx.dataplatform.ingestion.source.taobao;

/**
 * 淘宝闪购回调处理中的协议级失败。
 *
 * <p>职责：携带一个稳定的错误码（{@code TAOBAO_*} 大写下划线），供原始证据表
 * {@code failure_code}、日志与验收断言共同引用。</p>
 */
public class TaobaoProtocolException extends RuntimeException {

    private final String code;

    public TaobaoProtocolException(String code) {
        super(code);
        this.code = code;
    }

    public TaobaoProtocolException(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
