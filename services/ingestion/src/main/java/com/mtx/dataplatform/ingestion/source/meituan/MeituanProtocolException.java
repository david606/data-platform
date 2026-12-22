package com.mtx.dataplatform.ingestion.source.meituan;

/**
 * 美团回调处理中的协议级失败。
 *
 * <p>职责：携带一个<b>稳定</b>的错误码（{@code MEITUAN_*} 大写下划线），供原始证据表
 * {@code failure_code}、日志与验收断言共同引用。错误码一旦发布不得随意改名。</p>
 *
 * <p>为什么不用通用异常：适配器需要把「格式错误 / 缺失字段 / 类型不匹配 / 验签失败」
 * 区分成可判定的结果，而不是笼统的 400。调用方与验收脚本都依赖这些码做精确断言。</p>
 */
public class MeituanProtocolException extends RuntimeException {

    private final String code;

    public MeituanProtocolException(String code) {
        super(code);
        this.code = code;
    }

    public MeituanProtocolException(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
