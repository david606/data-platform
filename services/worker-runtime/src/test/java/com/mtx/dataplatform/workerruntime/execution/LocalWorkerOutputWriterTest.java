package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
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
        String output = "{\"rows\":[{\"order_id\":\"A-1\"},{\"order_id\":\"A-2\"},{\"order_id\":\"A-3\"}]}";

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
                        + "\"physicalObjectVersion\":\"sha256:0c4320c470eeafebfbb8fb567494e1434dcc5e0fd6700800d82a4c8661b6f9f2\","
                        + "\"schemaDigest\":\"fbedd0a546d42914c3aba5c046c2b4e24c33a7e04d1b9df5a8f486df45dc991c\","
                        + "\"contentDigest\":\"0c4320c470eeafebfbb8fb567494e1434dcc5e0fd6700800d82a4c8661b6f9f2\","
                        + "\"rowCount\":3,\"byteSize\":67}]}"
        );
        assertThat(artifact.manifestDigest())
                .isEqualTo("c2e337da45437a1e83db392b266c0d0a9bded8d3d7d56e624ef23b51d508180b");
        assertThat(artifact.resultDigest())
                .isEqualTo("f7e3db69b95ed57c1c635d48fc440e4fc41d93155076667bb73cce8492e164a2");
        assertThat(manifest.path("manifestVersion").asText()).isEqualTo("2");
        assertThat(member.path("storageEngine").asText()).isEqualTo("LOCAL_FILE");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("local-worker-output-v1");
        assertThat(manifest.path("taskId").asText()).isEqualTo("task-1");
        assertThat(manifest.path("attemptId").asText()).isEqualTo("attempt-1");
        assertThat(manifest.path("fencingToken").asLong()).isEqualTo(7);
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("localobject://task-1/attempt-1/7/objects/output.json");
        assertThat(member.path("contentDigest").asText()).isEqualTo(outputDigest);
        assertThat(member.path("schemaDigest").asText()).isEqualTo(PocReadModel.workerOutputSchemaDigestV2());
        assertThat(member.path("rowCount").asLong()).isEqualTo(3);
        assertThat(member.path("byteSize").asLong()).isEqualTo(output.getBytes(StandardCharsets.UTF_8).length);
        assertThat(artifact.manifestDigest()).isEqualTo(sha256(manifestBytes));
        assertThat(artifact.resultDigest()).isNotEqualTo(artifact.manifestDigest());
    }

    @Test
    void sameAttemptAndSameContentAreIdempotentButDifferentContentCannotOverwrite() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        var first = writer.persist("task-1", "attempt-1", 7, rows("first"));
        var retry = writer.persist("task-1", "attempt-1", 7, rows("first"));

        assertThat(retry).isEqualTo(first);
        assertThatThrownBy(() -> writer.persist("task-1", "attempt-1", 7, rows("different")))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
    }

    @Test
    void differentFencingTokenUsesAnIsolatedOutputNamespace() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        var first = writer.persist("task-1", "attempt-1", 7, rows("token-seven"));
        var second = writer.persist("task-1", "attempt-1", 8, rows("token-eight"));

        assertThat(first.outputManifestRef()).contains("/7/");
        assertThat(second.outputManifestRef()).contains("/8/");
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/objects/output.json")))
                .isEqualTo(rows("token-seven"));
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/8/objects/output.json")))
                .isEqualTo(rows("token-eight"));
    }

    @Test
    void rejectsUnsafeIdentitySegments() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        assertThatThrownBy(() -> writer.persist("../task", "attempt-1", 7, rows("x")))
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

        assertThatThrownBy(() -> writer.persist("task-link", "attempt-1", 7, rows("payload")))
                .isInstanceOf(LocalWorkerOutputWriter.OutputStorageException.class);
        assertThat(outside.resolve("attempt-1")).doesNotExist();
        Files.deleteIfExists(link);
        Files.deleteIfExists(outside);
    }


    @Test
    void differentClaimGenerationsUseIsolatedNamespacesAndManifestIdentity() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        var first = writer.persistForClaim("task-1", "attempt-1", 7, 1, rows("generation-one"));
        var second = writer.persistForClaim("task-1", "attempt-1", 7, 2, rows("generation-two"));

        assertThat(first.outputManifestRef())
                .isEqualTo("localmanifest://task-1/attempt-1/7/1/manifest.json");
        assertThat(second.outputManifestRef())
                .isEqualTo("localmanifest://task-1/attempt-1/7/2/manifest.json");
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/1/objects/output.json")))
                .isEqualTo(rows("generation-one"));
        assertThat(Files.readString(tempDir.resolve("task-1/attempt-1/7/2/objects/output.json")))
                .isEqualTo(rows("generation-two"));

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
                        + "\"physicalObjectVersion\":\"sha256:533722599257aadac370a1a47a17a60cba8f9613a544662bcdcd8190400acb34\","
                        + "\"schemaDigest\":\"fbedd0a546d42914c3aba5c046c2b4e24c33a7e04d1b9df5a8f486df45dc991c\","
                        + "\"contentDigest\":\"533722599257aadac370a1a47a17a60cba8f9613a544662bcdcd8190400acb34\","
                        + "\"rowCount\":1,\"byteSize\":40}]}");
        assertThat(first.manifestDigest())
                .isEqualTo("72ce3b211d19aeb79886253d298896f9dc62fad4704fd3cfa8e7d07f00f70e68");
        assertThat(first.resultDigest())
                .isEqualTo("70dc4dce27b67377cc0687fad96a060dbd1f7ea14e2667a937307961b9bc0b42");
    }

    @Test
    void rejectsNonPositiveClaimGeneration() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        assertThatThrownBy(() -> writer.persistForClaim("task-1", "attempt-1", 7, 0, rows("x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.persistForClaim("task-1", "attempt-1", 7, -1, rows("x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void contractViolationsLeaveNoDirectoryObjectOrManifestBehind() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);
        for (String invalid : new String[]{
                "mock-executor-output", "[]", "{}", "{\"rows\":{}}", "{\"rows\":[1]}",
                "{\"rows\":[{}]}", "{\"rows\":[{\"order_id\":null}]}", "{\"rows\":[{\"order_id\":1}]}",
                "{\"rows\":[{\"order_id\":\" \"}]}", "\uFEFF{\"rows\":[]}", "{\"rows\":[\"\uD800\"]}", ""
        }) {
            assertThatThrownBy(() -> writer.persistForClaim("task-bad", "attempt-1", 7, 1, invalid))
                    .isInstanceOf(WorkerOutputContentContract.WorkerOutputContentException.class);
        }

        assertThat(tempDir.resolve("task-bad")).doesNotExist();
        try (var entries = Files.list(tempDir)) {
            assertThat(entries).isEmpty();
        }
    }

    @Test
    void invalidUtf8StringIsReportedAsUtf8Invalid() {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        assertThatThrownBy(() -> writer.persistForClaim(
                "task-bad", "attempt-1", 7, 1, "{\"rows\":[{\"order_id\":\"\uDC00\"}]}"))
                .isInstanceOfSatisfying(WorkerOutputContentContract.WorkerOutputContentException.class,
                        exception -> assertThat(exception.code()).isEqualTo("WORKER_OUTPUT_UTF8_INVALID"));
        assertThat(tempDir.resolve("task-bad")).doesNotExist();
    }

    @Test
    void acceptsEmptyRowsAndUnknownFieldsAndRecordsExactRowCountInTheManifest() throws Exception {
        LocalWorkerOutputWriter writer = new LocalWorkerOutputWriter(tempDir.toString(), mapper);

        writer.persistForClaim("task-1", "attempt-empty", 7, 1, "{\"rows\":[]}");
        writer.persistForClaim("task-1", "attempt-extra", 7, 1,
                "{\"output_type\":\"X\",\"rows\":[{\"order_id\":\"A\",\"extra\":1},{\"order_id\":\"A\"}]}");

        assertThat(mapper.readTree(Files.readAllBytes(tempDir.resolve("task-1/attempt-empty/7/1/manifest.json")))
                .path("members").get(0).path("rowCount").asLong(-1)).isZero();
        assertThat(mapper.readTree(Files.readAllBytes(tempDir.resolve("task-1/attempt-extra/7/1/manifest.json")))
                .path("members").get(0).path("rowCount").asLong(-1)).isEqualTo(2);
    }

    private static String rows(String orderId) {
        return "{\"rows\":[{\"order_id\":\"" + orderId + "\"}]}";
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
