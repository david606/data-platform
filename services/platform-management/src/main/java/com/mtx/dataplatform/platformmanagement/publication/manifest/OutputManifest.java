package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.util.List;

/**
 * <pre>
 * 已解析的 Output Manifest
 * 用途：承载通过 V1 正文结构、执行身份和物理定位隔离校验的不可变 Manifest 语义。
 * 1. manifestVersion 对应数据库 manifest_schema_version，不代表 Worker 执行结果摘要。
 * 2. 摘要字段保留为十六进制文本；原始正文摘要必须由调用方针对原始 bytes 单独计算。
 * 3. 成员集合在构造时复制，避免解析结果被调用方增删成员。
 * </pre>
 */
public record OutputManifest(
        String manifestId,
        String manifestVersion,
        String taskId,
        String attemptId,
        long fencingToken,
        Long claimGeneration,
        List<Member> members
) {
    public OutputManifest {
        if (claimGeneration != null && claimGeneration < 1) {
            throw new IllegalArgumentException("claimGeneration must be positive when present");
        }
        members = List.copyOf(members);
    }

    /**
     * <pre>
     * Manifest V1 物理对象类型
     * 用途：提供不绑定 Doris 实现细节的首期逻辑对象分类。
     * </pre>
     */
    public enum ObjectKind {
        TABLE,
        PARTITION,
        OBJECT
    }

    /**
     * <pre>
     * Output Manifest 成员
     * 用途：描述一个逻辑输出对象及其不可变物理定位、版本和摘要证据。
     * </pre>
     */
    public record Member(
            String objectKey,
            String logicalObjectId,
            ObjectKind objectKind,
            String physicalLocator,
            String physicalObjectVersion,
            String schemaDigest,
            String contentDigest,
            Long rowCount,
            Long byteSize,
            String storageEngine,
            String storageProfileId
    ) {
        public Member(String objectKey, String logicalObjectId, ObjectKind objectKind, String physicalLocator,
                      String physicalObjectVersion, String schemaDigest, String contentDigest,
                      Long rowCount, Long byteSize) {
            this(objectKey, logicalObjectId, objectKind, physicalLocator, physicalObjectVersion,
                    schemaDigest, contentDigest, rowCount, byteSize, null, null);
        }
    }
}
