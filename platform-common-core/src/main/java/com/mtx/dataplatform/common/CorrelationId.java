package com.mtx.dataplatform.common;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * <pre>
 * 请求关联 ID 值对象
 * 用途：统一校验和创建跨服务日志追踪使用的 Correlation ID。
 * 1. 只允许 1 到 128 位字母、数字及安全分隔符，避免不可信 Header 注入日志内容。
 * 2. 不可信输入不符合格式时生成新的 UUID，不把非法值传入日志上下文。
 * </pre>
 */
public record CorrelationId(String value) {
    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    /**
     * <pre>
     * 校验关联 ID
     * 用途：保证值对象创建后始终持有符合白名单格式的标识。
     * </pre>
     */
    public CorrelationId {
        if (value == null || !SAFE_VALUE.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid correlation id");
        }
    }

    /**
     * <pre>
     * 创建新的关联 ID
     * 用途：在请求未提供有效关联 ID 时生成 UUID。
     * </pre>
     */
    public static CorrelationId create() {
        return new CorrelationId(UUID.randomUUID().toString());
    }

    /**
     * <pre>
     * 规范化不可信关联 ID
     * 用途：接受符合白名单的外部值，否则生成新的关联 ID。
     * </pre>
     */
    public static CorrelationId fromUntrusted(String candidate) {
        return candidate != null && SAFE_VALUE.matcher(candidate).matches()
                ? new CorrelationId(candidate)
                : create();
    }
}
