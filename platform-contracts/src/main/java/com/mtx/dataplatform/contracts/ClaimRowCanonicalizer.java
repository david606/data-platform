package com.mtx.dataplatform.contracts;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * 「按 Claim 身份隔离的单行输出」的统一规范化字节编码。
 *
 * <p>用途：写入端（Worker 生成 Content Digest）与验证端（Platform Management 按摘要核验物理行）
 * 必须使用完全相同的编码，否则两端摘要不同会导致已发布数据无法读取。把编码集中在这里，
 * 新增输出类型只需按声明顺序提供字段值，不必各自实现序列化。</p>
 *
 * <p>编码规则（易误解行为，修改会改变所有已发布摘要）：</p>
 * <ol>
 *   <li>按字段顺序依次写出，不使用分隔符；</li>
 *   <li>每个值先写 4 字节大端长度前缀，再写 UTF-8 字节；</li>
 *   <li>长度前缀消除了分隔符碰撞，因此字段内容可以包含任意字符；</li>
 *   <li>{@code null} 不被接受：可空列必须显式编码为约定标记，避免「空字符串」与「缺失」混淆。</li>
 * </ol>
 *
 * <p>该编码刻意与 JSON 属性顺序、平台默认 Locale、默认时区无关，保证跨 JVM 可复现。</p>
 */
public final class ClaimRowCanonicalizer {

    private ClaimRowCanonicalizer() {
    }

    /** 按给定顺序编码字段值；所有值必须非 null。 */
    public static byte[] canonicalBytes(List<String> values) {
        Objects.requireNonNull(values, "values");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (String value : values) {
            Objects.requireNonNull(value, "canonical field value must not be null");
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            output.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            output.writeBytes(bytes);
        }
        return output.toByteArray();
    }

    /** 规范化字节的 SHA-256，小写十六进制。 */
    public static String contentDigest(List<String> values) {
        return sha256Hex(canonicalBytes(values));
    }

    /** 小写十六进制 SHA-256。 */
    public static String sha256Hex(byte[] content) {
        Objects.requireNonNull(content, "content");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
