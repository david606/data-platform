package com.mtx.dataplatform.ingestion.source.fuiou;

/**
 * 富友订单推送协议级失败。
 *
 * <p>错误码使用 {@code FUIOU_*} 大写下划线，供原始证据表、日志与验收断言共用。</p>
 */
public class FuiouProtocolException extends RuntimeException {

    private final String code;

    public FuiouProtocolException(String code) {
        super(code);
        this.code = code;
    }

    public FuiouProtocolException(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
