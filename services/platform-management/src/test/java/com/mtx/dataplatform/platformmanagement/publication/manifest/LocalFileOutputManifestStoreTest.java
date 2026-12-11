package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * 本地受控 Manifest 存储适配器测试
 * 用途：验证原始正文读取、Not Found 语义、Attempt 隔离和路径安全边界。
 * </pre>
 */
class LocalFileOutputManifestStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldReadOriginalManifestBytesAndReturnFileVersion() throws IOException {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());
        byte[] expected = "{ \"manifestId\" : \"m-1\" }\n".getBytes(StandardCharsets.UTF_8);
        Path manifest = tempDir.resolve("task-1/attempt-1/7/manifest.json");
        Files.createDirectories(manifest.getParent());
        Files.write(manifest, expected);

        OutputManifestResolver.ResolvedOutputManifest resolved =
                store.resolve("localmanifest://task-1/attempt-1/7/manifest.json");

        assertThat(resolved.content()).containsExactly(expected);
        assertThat(resolved.objectVersion()).startsWith("localfs:v1:");
        assertThat(resolved.claimGeneration()).isNull();
    }

    @Test
    void shouldReadManifestFromClaimGenerationNamespace() throws IOException {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());
        byte[] expected = "{ \"manifestId\" : \"m-claim-3\" }\n".getBytes(StandardCharsets.UTF_8);
        Path manifest = tempDir.resolve("task-1/attempt-1/7/3/manifest.json");
        Files.createDirectories(manifest.getParent());
        Files.write(manifest, expected);

        OutputManifestResolver.ResolvedOutputManifest resolved =
                store.resolve("localmanifest://task-1/attempt-1/7/3/manifest.json");

        assertThat(resolved.content()).containsExactly(expected);
        assertThat(resolved.objectVersion()).startsWith("localfs:v1:");
        assertThat(resolved.claimGeneration()).isEqualTo(3L);
    }

    @Test
    void shouldRejectInvalidClaimGenerationInManifestReference() {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());

        assertThatThrownBy(() ->
                store.resolve("localmanifest://task-1/attempt-1/7/0/manifest.json"))
                .isInstanceOf(OutputManifestResolver.ManifestReferenceInvalidException.class);

        assertThatThrownBy(() ->
                store.resolve("localmanifest://task-1/attempt-1/7/not-a-generation/manifest.json"))
                .isInstanceOf(OutputManifestResolver.ManifestReferenceInvalidException.class);
    }

    @Test
    void shouldDistinguishMissingManifestFromReadFailure() {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());

        assertThatThrownBy(() ->
                store.resolve("localmanifest://task-1/attempt-1/7/manifest.json"))
                .isInstanceOf(OutputManifestResolver.ManifestNotFoundException.class);
    }

    @Test
    void shouldRejectUnsupportedOrNonCanonicalManifestReferences() {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());

        assertThatThrownBy(() ->
                store.resolve("file:///tmp/manifest.json"))
                .isInstanceOf(OutputManifestResolver.ManifestReferenceInvalidException.class);

        assertThatThrownBy(() ->
                store.resolve("localmanifest://task-1/attempt-1/7/%2e%2e/manifest.json"))
                .isInstanceOf(OutputManifestResolver.ManifestReferenceInvalidException.class);
    }

    @Test
    void shouldAllowOnlyTheExactTaskAttemptAndFencingNamespace() {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());
        String locator = "localobject://task-1/attempt-1/7/part-0001.parquet";

        assertThat(store.isAllowedForAttempt(locator, "task-1", "attempt-1", 7, null)).isTrue();
        assertThat(store.isAllowedForAttempt(locator, "task-1", "attempt-1", 7, 3L)).isFalse();
        assertThat(store.isAllowedForAttempt(
                "localobject://task-1/attempt-1/7/3/objects/output.json", "task-1", "attempt-1", 7, 3L
        )).isTrue();
        assertThat(store.isAllowedForAttempt(
                "localobject://task-1/attempt-1/7/4/objects/output.json", "task-1", "attempt-1", 7, 3L
        )).isFalse();
        assertThat(store.isAllowedForAttempt(
                "localobject://task-1/attempt-1/7/3/objects/output.json", "task-1", "attempt-1", 7, null
        )).isFalse();
        assertThat(store.isAllowedForAttempt(locator, "task-2", "attempt-1", 7, null)).isFalse();
        assertThat(store.isAllowedForAttempt(locator, "task-1", "attempt-2", 7, null)).isFalse();
        assertThat(store.isAllowedForAttempt(locator, "task-1", "attempt-1", 8, null)).isFalse();
        assertThat(store.isAllowedForAttempt("https://example.com/object", "task-1", "attempt-1", 7, null)).isFalse();
        assertThat(store.isAllowedForAttempt(
                "localobject://task-1/attempt-1/7/../other.parquet", "task-1", "attempt-1", 7, null
        )).isFalse();
    }

    @Test
    void shouldRejectSymbolicLinkThatEscapesTheConfiguredRoot() throws IOException {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(tempDir.toString());
        Path outside = tempDir.getParent().resolve("outside-manifest-" + System.nanoTime());
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("manifest.json"), "{}");
        Path attemptDirectory = tempDir.resolve("task-1/attempt-1/7");
        Files.createDirectories(attemptDirectory.getParent());
        try {
            Files.createSymbolicLink(attemptDirectory, outside);
        } catch (UnsupportedOperationException | IOException | SecurityException exception) {
            return;
        }

        try {
            assertThatThrownBy(() ->
                    store.resolve("localmanifest://task-1/attempt-1/7/manifest.json"))
                    .isInstanceOf(OutputManifestResolver.ManifestReadException.class);
        } finally {
            Files.deleteIfExists(outside.resolve("manifest.json"));
            Files.deleteIfExists(outside);
        }
    }
}
