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
        assertThat(new String(manifestBytes, StandardCharsets.UTF_8)).isEqualTo(
                "{\"manifestId\":\"ba93ae544c562114ce9e1e6fbd955759\",\"manifestVersion\":\"2\","
                        + "\"taskId\":\"task-1\",\"attemptId\":\"attempt-1\",\"fencingToken\":7,\"members\":[{"
                        + "\"objectKey\":\"output.json\",\"logicalObjectId\":\"worker-output\",\"objectKind\":\"OBJECT\","
                        + "\"storageEngine\":\"LOCAL_FILE\",\"storageProfileId\":\"local-worker-output-v1\","
                        + "\"physicalLocator\":\"localobject://task-1/attempt-1/7/objects/output.json\","
                        + "\"physicalObjectVersion\":\"sha256:0a1952e4361b61e16dbdcac2e26925e489c8bc81fe637ea3f5af424f0fe882af\","
                        + "\"schemaDigest\":\"c261af7c254ded9eb63ec2e2d22562c39d2b0463257463665bde693d73d57cb0\","
                        + "\"contentDigest\":\"0a1952e4361b61e16dbdcac2e26925e489c8bc81fe637ea3f5af424f0fe882af\","
                        + "\"byteSize\":16}]}"
        );
        assertThat(artifact.manifestDigest())
                .isEqualTo("869e08d9dab74c4facda6839ddfaf968a114dee690ecd1266fb0886b194e28f9");
        assertThat(artifact.resultDigest())
                .isEqualTo("d98efd9d5b9439ff4d6a42e51678d95264de6a49843c8ae9afbbf6eaaeff8179");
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
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/1/manifest.json")))
                .isEqualTo("{\"manifestId\":\"616e2fbfe0b48c79592aa0209a2a5df7\",\"manifestVersion\":\"2\","
                        + "\"taskId\":\"task-1\",\"attemptId\":\"attempt-1\",\"fencingToken\":7,\"claimGeneration\":1,"
                        + "\"members\":[{\"objectKey\":\"output.json\",\"logicalObjectId\":\"worker-output\","
                        + "\"objectKind\":\"OBJECT\",\"storageEngine\":\"LOCAL_FILE\","
                        + "\"storageProfileId\":\"local-worker-output-v1\","
                        + "\"physicalLocator\":\"localobject://task-1/attempt-1/7/1/objects/output.json\","
                        + "\"physicalObjectVersion\":\"sha256:e5575b3e5b0c9f802c74b4b7b37c4def9519c042680f13afdaf8e03fc884258c\","
                        + "\"schemaDigest\":\"c261af7c254ded9eb63ec2e2d22562c39d2b0463257463665bde693d73d57cb0\","
                        + "\"contentDigest\":\"e5575b3e5b0c9f802c74b4b7b37c4def9519c042680f13afdaf8e03fc884258c\","
                        + "\"byteSize\":14}]}");
        assertThat(first.manifestDigest())
                .isEqualTo("e75b26dd0417cc1014d428a17eebf26444d26568380cdb5a0d6a77c3b368388a");
        assertThat(first.resultDigest())
                .isEqualTo("e1d04d95e2738b128dabdb619ffa912a31aedfe89a4343fb0b680825349729cc");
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
