package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Worker 本地输出写入器测试
 * 用途：验证输出对象与 Manifest 的固定引用、摘要语义、不可变写入和 Attempt 命名空间隔离。
 * </pre>
 */
class LocalWorkerOutputWriterTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void writesOutputAndManifestWithStableReferencesAndSeparateDigests() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);
        String output = "{\"rows\":[1,2,3]}";

        var artifact = writer.persist("task-1", "attempt-1", 7, output);

        Path attemptDirectory = tempDir.resolve("task-1/attempt-1/7");
        Path outputFile = attemptDirectory.resolve("objects/output.json");
        Path manifestFile = attemptDirectory.resolve("manifest.json");
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        JsonNode manifest = mapper.readTree(manifestBytes);
        JsonNode member = manifest.path("members").get(0);
        String outputDigest = sha256(output.getBytes(StandardCharsets.UTF_8));

        assertThat(artifact.outputManifestRef())
                .isEqualTo("localmanifest://task-1/attempt-1/7/manifest.json");
        assertThat(Files.readString(outputFile)).isEqualTo(output);
        assertThat(manifest.path("manifestVersion").asText()).isEqualTo("2");
        assertThat(member.path("storageEngine").asText()).isEqualTo("LOCAL_FILE");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("local-worker-output-v1");
        assertThat(manifest.path("taskId").asText()).isEqualTo("task-1");
        assertThat(manifest.path("attemptId").asText()).isEqualTo("attempt-1");
        assertThat(manifest.path("fencingToken").asLong()).isEqualTo(7);
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("localobject://task-1/attempt-1/7/objects/output.json");
        assertThat(member.path("contentDigest").asText()).isEqualTo(outputDigest);
        assertThat(artifact.manifestDigest()).isEqualTo(sha256(manifestBytes));
        assertThat(artifact.resultDigest()).isNotEqualTo(artifact.manifestDigest());
    }

    @Test
    void sameAttemptAndSameContentAreIdempotentButDifferentContentCannotOverwrite() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        var first = writer.persist("task-1", "attempt-1", 7, "first");
        var retry = writer.persist("task-1", "attempt-1", 7, "first");

        assertThat(retry).isEqualTo(first);
        assertThatThrownBy(() -> writer.persist("task-1", "attempt-1", 7, "different"))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
    }

    @Test
    void differentFencingTokenUsesAnIsolatedOutputNamespace() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        var first = writer.persist("task-1", "attempt-1", 7, "token-seven");
        var second = writer.persist("task-1", "attempt-1", 8, "token-eight");

        assertThat(first.outputManifestRef()).contains("/7/");
        assertThat(second.outputManifestRef()).contains("/8/");
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/objects/output.json")))
                .isEqualTo("token-seven");
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/8/objects/output.json")))
                .isEqualTo("token-eight");
    }

    @Test
    void rejectsUnsafeIdentitySegments() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        assertThatThrownBy(() -> writer.persist("../task", "attempt-1", 7, "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsSymlinkedAttemptDirectoryWithoutWritingOutsideRoot() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);
        Path outside = tempDir.getParent().resolve("worker-output-outside-" + System.nanoTime());
        Files.createDirectories(outside);
        Path link = tempDir.resolve("task-link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException exception) {
            return;
        }

        assertThatThrownBy(() -> writer.persist("task-link", "attempt-1", 7, "payload"))
                .isInstanceOf(LocalWorkerOutputWriter.OutputStorageException.class);
        assertThat(outside.resolve("attempt-1")).doesNotExist();
        Files.deleteIfExists(link);
        Files.deleteIfExists(outside);
    }


    @Test
    void differentClaimGenerationsUseIsolatedNamespacesAndManifestIdentity() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        var first = writer.persistForClaim("task-1", "attempt-1", 7, 1, "generation-one");
        var second = writer.persistForClaim("task-1", "attempt-1", 7, 2, "generation-two");

        assertThat(first.outputManifestRef())
                .isEqualTo("localmanifest://task-1/attempt-1/7/1/manifest.json");
        assertThat(second.outputManifestRef())
                .isEqualTo("localmanifest://task-1/attempt-1/7/2/manifest.json");
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/1/objects/output.json")))
                .isEqualTo("generation-one");
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/2/objects/output.json")))
                .isEqualTo("generation-two");

        JsonNode firstManifest = mapper.readTree(Files.readAllBytes(
                tempDir.resolve("task-1/attempt-1/7/1/manifest.json")));
        JsonNode secondManifest = mapper.readTree(Files.readAllBytes(
                tempDir.resolve("task-1/attempt-1/7/2/manifest.json")));
        assertThat(firstManifest.path("claimGeneration").asLong()).isEqualTo(1);
        assertThat(secondManifest.path("claimGeneration").asLong()).isEqualTo(2);
        assertThat(firstManifest.path("manifestId").asText())
                .isNotEqualTo(secondManifest.path("manifestId").asText());
        assertThat(firstManifest.path("members").get(0).path("physicalLocator").asText())
                .contains("/7/1/");
        assertThat(secondManifest.path("members").get(0).path("physicalLocator").asText())
                .contains("/7/2/");
    }

    @Test
    void rejectsNonPositiveClaimGeneration() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        assertThatThrownBy(() -> writer.persistForClaim("task-1", "attempt-1", 7, 0, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.persistForClaim("task-1", "attempt-1", 7, -1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
