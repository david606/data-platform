package com.mtx.dataplatform.contracts;

/**
 * 可规范化摘要的物理业务行。
 *
 * <p>用途：Worker 写入端（生成摘要并写 Manifest）与 Platform Management 验证端（按摘要核验物理行）
 * 必须使用同一套字节编码口径，否则两端各自序列化会得到不同摘要，导致已发布数据无法读取。</p>
 *
 * <p>实现约束：{@link #canonicalBytes()} 必须是确定性的——固定字段顺序、长度前缀或等价的无歧义编码，
 * 不依赖 JSON 属性顺序、默认 Locale 或平台默认时区；{@link #contentDigest()} 必须是该字节序列的
 * 小写十六进制 SHA-256。两个内容相同的行必须产生相同摘要，内容不同必须产生不同摘要。</p>
 */
public interface CanonicalRow {

    /** 规范化字节编码；同一逻辑内容在任何 JVM 上必须得到相同字节。 */
    byte[] canonicalBytes();

    /** 规范化字节的 SHA-256，小写十六进制。 */
    String contentDigest();
}
