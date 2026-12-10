package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <pre>
 * Output Manifest 受控读取端口测试替身
 * 用途：为 Publication Control 单元测试提供可重复、无外部存储依赖的 Manifest 正文读取。
 * 1. 仅存在于 test source，不参与 Spring 生产组件扫描。
 * 2. 按精确 manifestRef 返回固定原始字节和对象版本，不执行网络或文件系统访问。
 * 3. 未登记引用返回确定性 Not Found；测试可注入读取异常覆盖依赖故障分支。
 * </pre>
 */
final class FakeOutputManifestResolver implements OutputManifestResolver {

    private final Map<String, ResolvedOutputManifest> manifests = new ConcurrentHashMap<>();
    private final Map<String, RuntimeException> failures = new ConcurrentHashMap<>();

    void put(String manifestRef, byte[] content, String objectVersion) {
        manifests.put(manifestRef, new ResolvedOutputManifest(content, objectVersion));
        failures.remove(manifestRef);
    }

    void fail(String manifestRef, RuntimeException failure) {
        failures.put(manifestRef, failure);
        manifests.remove(manifestRef);
    }

    @Override
    public ResolvedOutputManifest resolve(String manifestRef) {
        RuntimeException failure = failures.get(manifestRef);
        if (failure != null) {
            throw failure;
        }
        ResolvedOutputManifest manifest = manifests.get(manifestRef);
        if (manifest == null) {
            throw new ManifestNotFoundException(manifestRef);
        }
        return new ResolvedOutputManifest(manifest.content(), manifest.objectVersion());
    }
}
