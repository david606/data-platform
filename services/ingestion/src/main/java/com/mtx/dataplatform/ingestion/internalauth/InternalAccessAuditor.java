package com.mtx.dataplatform.ingestion.internalauth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * <pre>
 * 内部接口访问审计。
 *
 * 记录内容（结构化、单行）：
 *   event=RAW_PAYLOAD_ACCESS
 *   serviceId=<调用方服务标识>
 *   ingestionRecordId=<被访问资源>
 *   outcome=ALLOWED|DENIED|NOT_FOUND
 *   reason=<稳定结论码>
 *   method / path
 *
 * 明确禁止记录：
 *   - 原始报文内容
 *   - PII 字段值
 *   - 完整请求体
 *   - 服务令牌（含其长度、前缀或哈希）
 *   - 可能包含敏感信息的异常详情（本类不接受 Throwable 参数）
 *
 * 审计失败/拒绝不得静默忽略：所有分支都必须调用本类。
 * </pre>
 */
@Component
public class InternalAccessAuditor {

    private static final Logger log = LoggerFactory.getLogger(InternalAccessAuditor.class);

    /** 记录一次原始报文读取尝试。 */
    public void rawPayloadAccess(String serviceId, String ingestionRecordId,
                                 Outcome outcome, String reason, String httpMethod, String path) {
        // 令牌与报文内容永远不进入这里：本方法签名不接受它们。
        log.info("event=RAW_PAYLOAD_ACCESS serviceId={} ingestionRecordId={} outcome={} reason={} method={} path={}",
                safe(serviceId), safe(ingestionRecordId), outcome, safe(reason), safe(httpMethod), safe(path));
    }

    /**
     * 清洗不可信输入。
     *
     * <p>服务标识来自请求头，属于不可信输入：限制长度与字符集，避免日志注入
     * （换行可伪造日志行）。路径同理。</p>
     */
    private static String safe(String value) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        String trimmed = value.trim();
        // 只保留可见 ASCII 安全子集；换行、制表符、控制字符一律替换。
        StringBuilder builder = new StringBuilder(Math.min(trimmed.length(), 128));
        for (int i = 0; i < trimmed.length() && builder.length() < 128; i++) {
            char ch = trimmed.charAt(i);
            builder.append((ch >= 0x20 && ch < 0x7F) ? ch : '_');
        }
        return builder.toString();
    }

    /** 访问结果。 */
    public enum Outcome {
        /** 认证与授权均通过，且资源存在。 */
        ALLOWED,
        /** 认证或授权失败。 */
        DENIED,
        /** 已认证且已授权，但资源不存在。 */
        NOT_FOUND
    }

    /** 稳定结论码，供审计与排障使用。不得包含敏感值。 */
    public static final class Reason {
        public static final String VERIFIED = "VERIFIED";
        public static final String AUTH_NOT_CONFIGURED = "INTERNAL_AUTH_NOT_CONFIGURED";
        public static final String TOKEN_MISSING = "SERVICE_TOKEN_MISSING";
        public static final String TOKEN_INVALID = "SERVICE_TOKEN_INVALID";
        public static final String SERVICE_NOT_PERMITTED = "SERVICE_NOT_PERMITTED";
        public static final String RESOURCE_NOT_FOUND = "RESOURCE_NOT_FOUND";
        public static final String METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED";

        private Reason() {
        }
    }
}
