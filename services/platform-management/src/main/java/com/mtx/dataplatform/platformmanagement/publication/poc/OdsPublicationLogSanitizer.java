package com.mtx.dataplatform.platformmanagement.publication.poc;

import java.util.regex.Pattern;

/**
 * 防止编排日志泄漏 URL 凭证或常见 secret 形态。
 */
public final class OdsPublicationLogSanitizer {

    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(password|passwd|token|secret|authorization)\\s*[=:]\\s*\\S+");

    private OdsPublicationLogSanitizer() {
    }

    public static String sanitize(String message) {
        if (message == null) {
            return "";
        }
        String sanitized = message.replaceAll("(?i)(://)[^/@:]+:[^/@]+@", "$1***:***@");
        return SENSITIVE.matcher(sanitized).replaceAll("$1=***");
    }
}