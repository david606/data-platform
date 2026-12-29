package com.mtx.dataplatform.ingestion.source.jd;

/**
 * 京东 newOrder 回调协议级失败。
 *
 * <p>错误码使用 {@code JD_*} 大写下划线，供原始证据表、日志与验收断言共用。
 * 协议失败不得伪装成验签失败成功 ACK。</p>
 */
public class JdProtocolException extends RuntimeException {

    private final String code;

    public JdProtocolException(String code) {
        super(code);
        this.code = code;
    }

    public JdProtocolException(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
