package com.mtx.dataplatform.platformmanagement.publication.manifest;

/**
 * <pre>
 * Output Manifest 受控读取端口
 * 用途：为 Publication Control 提供按不可变引用读取 Manifest 原始正文的存储边界。
 * 1. 实现必须限制可访问的存储命名空间和引用协议，不得把任意客户端 URL 直接交给 HTTP 客户端访问。
 * 2. 返回原始正文 bytes，调用方据此计算摘要；不得在 Resolver 内反序列化后重新序列化正文。
 * 3. 若底层存储提供对象版本或代次，必须原样返回，供调用方记录和诊断。
 * 4. Resolver 不访问 Publication Control 数据库，不判断 Task/Attempt 资格，也不推进发布状态。
 * 5. 生产环境必须接入真实受控存储实现；测试 Fake 不得注册为生产 Bean。
 * </pre>
 */
public interface OutputManifestResolver {

    /**
     * <pre>
     * 按受控引用读取 Manifest 原始正文
     * 用途：读取固定引用对应的不可变正文，并返回原始字节及可用的存储版本信息。
     * 1. 引用不存在时抛出 ManifestNotFoundException。
     * 2. 超时、权限服务故障或存储状态不确定时抛出 ManifestReadException，调用方必须失败关闭。
     * 3. 不得将依赖故障转换为“引用不存在”，也不得返回空正文表示成功。
     * </pre>
     */
    ResolvedOutputManifest resolve(String manifestRef);

    /**
     * <pre>
     * 已解析的 Output Manifest 正文
     * 用途：封装存储读取到的原始 Manifest 字节及底层存储提供的不可变版本标识。
     * 1. 构造和读取时复制 byte[]，避免调用方意外修改已读取内容。
     * 2. objectVersion 在底层存储不提供版本标识时允许为空；此时由不可变 manifestRef 保证引用稳定性。
     * </pre>
     */
    record ResolvedOutputManifest(byte[] content, String objectVersion, Long claimGeneration) {
        public ResolvedOutputManifest {
            if (content == null || content.length == 0) {
                throw new IllegalArgumentException("Manifest content must not be empty");
            }
            content = content.clone();
            if (objectVersion != null && objectVersion.isBlank()) {
                throw new IllegalArgumentException("objectVersion must be null or non-blank");
            }
            if (claimGeneration != null && claimGeneration < 1) {
                throw new IllegalArgumentException("claimGeneration must be positive when present");
            }
        }

        /** 兼容不携带 Claim Generation 元数据的旧版 Resolver 与测试替身。 */
        public ResolvedOutputManifest(byte[] content, String objectVersion) {
            this(content, objectVersion, null);
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }

    /**
     * <pre>
     * Output Manifest 引用格式无效
     * 用途：表示引用协议、Authority 或路径不符合受控本地存储格式。
     * 该异常是确定性输入错误，不应按存储依赖故障重试。
     * </pre>
     */
    final class ManifestReferenceInvalidException extends IllegalArgumentException {
        public ManifestReferenceInvalidException(String manifestRef, Throwable cause) {
            super("Output Manifest reference is invalid: " + manifestRef, cause);
        }
    }

    /**
     * <pre>
     * Output Manifest 引用不存在
     * 用途：表示受控存储明确确认指定不可变引用不存在。
     * 该异常只用于确定性 Not Found，不用于超时、鉴权失败或存储不可用。
     * </pre>
     */
    final class ManifestNotFoundException extends RuntimeException {
        public ManifestNotFoundException(String manifestRef) {
            super("Output Manifest not found: " + manifestRef);
        }
    }

    /**
     * <pre>
     * Output Manifest 读取失败
     * 用途：表示存储读取过程发生暂时性或不确定性故障，调用方可按策略重试。
     * 不得把此异常降级为 Manifest 不存在或跳过正文摘要校验。
     * </pre>
     */
    final class ManifestReadException extends RuntimeException {
        public ManifestReadException(String message, Throwable cause) {
            super(message, cause);
        }

        public ManifestReadException(String message) {
            super(message);
        }
    }
}
