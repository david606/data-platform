package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Output Manifest Resolver 测试替身契约测试
 * 用途：验证测试读取适配器的确定性行为以及原始正文封装的防御性复制。
 * 1. 成功读取必须保留正文原始字节和存储对象版本。
 * 2. 未登记引用与存储读取故障必须保持不同异常语义。
 * 3. 调用方修改输入或读取到的 byte[] 不得改变 Resolver 内保存的正文。
 * </pre>
 */
class FakeOutputManifestResolverTest {

    @Test
    void shouldReturnOriginalBytesAndObjectVersion() {
        FakeOutputManifestResolver resolver = new FakeOutputManifestResolver();
        byte[] original = "{\"manifestId\":\"m-1\"}".getBytes(StandardCharsets.UTF_8);
        resolver.put("manifest://attempt-1/output", original, "generation-7");

        original[0] = 'X';
        OutputManifestResolver.ResolvedOutputManifest resolved =
                resolver.resolve("manifest://attempt-1/output");

        assertThat(new String(resolved.content(), StandardCharsets.UTF_8))
                .isEqualTo("{\"manifestId\":\"m-1\"}");
        assertThat(resolved.objectVersion()).isEqualTo("generation-7");

        byte[] returned = resolved.content();
        returned[0] = 'Y';
        assertThat(new String(resolver.resolve("manifest://attempt-1/output").content(),
                StandardCharsets.UTF_8)).isEqualTo("{\"manifestId\":\"m-1\"}");
    }

    @Test
    void shouldDistinguishMissingReferenceFromReadFailure() {
        FakeOutputManifestResolver resolver = new FakeOutputManifestResolver();

        assertThatThrownBy(() -> resolver.resolve("manifest://missing"))
                .isInstanceOf(OutputManifestResolver.ManifestNotFoundException.class);

        resolver.fail("manifest://unavailable",
                new OutputManifestResolver.ManifestReadException("storage temporarily unavailable"));

        assertThatThrownBy(() -> resolver.resolve("manifest://unavailable"))
                .isInstanceOf(OutputManifestResolver.ManifestReadException.class)
                .hasMessageContaining("storage temporarily unavailable");
    }

    @Test
    void shouldRejectEmptyManifestContent() {
        assertThatThrownBy(() ->
                new OutputManifestResolver.ResolvedOutputManifest(new byte[0], "generation-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be empty");
    }
}
