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
 * Manifest 写入器按调用方指定的存储引擎序列化，并在写文件前拒绝非法身份。
 * DORIS 用例只写本地 manifest.json，不连接 Doris。
 */
class LocalWorkerManifestWriterTest {

    private static final String CONTENT_DIGEST =
            "e5575b3e5b0c9f802c74b4b7b37c4def9519c042680f13afdaf8e03fc884258c";
    private static final String DORIS_LOCATOR =
            "doris://data_platform_poc/poc_events/task-1/attempt-1/7/1";
    private static final String DORIS_MANIFEST =
            "{\"manifestId\":\"616e2fbfe0b48c79592aa0209a2a5df7\",\"manifestVersion\":\"2\","
                    + "\"taskId\":\"task-1\",\"attemptId\":\"attempt-1\",\"fencingToken\":7,\"claimGeneration\":1,"
                    + "\"members\":[{\"objectKey\":\"output.json\",\"logicalObjectId\":\"worker-output\","
                    + "\"objectKind\":\"OBJECT\",\"storageEngine\":\"DORIS\","
                    + "\"storageProfileId\":\"doris-poc-events-v1\","
                    + "\"physicalLocator\":\"doris://data_platform_poc/poc_events/task-1/attempt-1/7/1\","
                    + "\"physicalObjectVersion\":\"sha256:e5575b3e5b0c9f802c74b4b7b37c4def9519c042680f13afdaf8e03fc884258c\","
                    + "\"schemaDigest\":\"c261af7c254ded9eb63ec2e2d22562c39d2b0463257463665bde693d73d57cb0\","
                    + "\"contentDigest\":\"e5575b3e5b0c9f802c74b4b7b37c4def9519c042680f13afdaf8e03fc884258c\","
                    + "\"byteSize\":14}]}";

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void writesDorisManifestWithoutCreatingLocalOutputObject() throws Exception {
        Path root = tempDir.toRealPath();
        LocalWorkerManifestWriter writer = new LocalWorkerManifestWriter(root, mapper);
        Path attemptDirectory = root.resolve("task-1/attempt-1/7/1");
        writer.ensureDirectory(attemptDirectory);

        LocalWorkerManifestWriter.WrittenManifest written = writeDoris(writer, attemptDirectory, CONTENT_DIGEST);
        LocalWorkerManifestWriter.WrittenManifest retry = writeDoris(writer, attemptDirectory, CONTENT_DIGEST);

        Path manifestFile = attemptDirectory.resolve("manifest.json");
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        JsonNode member = mapper.readTree(manifestBytes).path("members").get(0);
        assertThat(retry).isEqualTo(written);
        assertThat(written.manifestRef()).isEqualTo("localmanifest://task-1/attempt-1/7/1/manifest.json");
        assertThat(new String(manifestBytes, StandardCharsets.UTF_8)).isEqualTo(DORIS_MANIFEST);
        assertThat(written.manifestDigest()).isEqualTo(sha256(manifestBytes));
        assertThat(member.path("storageEngine").asText()).isEqualTo("DORIS");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-poc-events-v1");
        assertThat(member.path("physicalLocator").asText()).isEqualTo(DORIS_LOCATOR);
        assertThat(attemptDirectory.resolve("objects/output.json")).doesNotExist();

        assertThatThrownBy(() -> writeDoris(writer, attemptDirectory, "0".repeat(64)))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThat(Files.readString(manifestFile)).isEqualTo(DORIS_MANIFEST);
    }

    @Test
    void rejectsIllegalStorageIdentityBeforeWritingManifest() throws Exception {
        Path root = tempDir.toRealPath();
        LocalWorkerManifestWriter writer = new LocalWorkerManifestWriter(root, mapper);
        Path absentDirectory = root.resolve("absent/attempt");
        assertThatThrownBy(() -> writeDoris(writer, absentDirectory, CONTENT_DIGEST, "doris", "doris-poc-events-v1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(absentDirectory).doesNotExist();

        Path attemptDirectory = root.resolve("task-1/attempt-1/7/1");
        writer.ensureDirectory(attemptDirectory);
        assertRejected(writer, attemptDirectory, null, "doris-poc-events-v1");
        assertRejected(writer, attemptDirectory, "", "doris-poc-events-v1");
        assertRejected(writer, attemptDirectory, "doris", "doris-poc-events-v1");
        assertRejected(writer, attemptDirectory, "LOCAL-FILE", "doris-poc-events-v1");
        assertRejected(writer, attemptDirectory, "A".repeat(65), "doris-poc-events-v1");
        assertRejected(writer, attemptDirectory, "DORIS", null);
        assertRejected(writer, attemptDirectory, "DORIS", "");
        assertRejected(writer, attemptDirectory, "DORIS", ".hidden");
        assertRejected(writer, attemptDirectory, "DORIS", "doris/poc");
        assertRejected(writer, attemptDirectory, "DORIS", "a".repeat(129));
        assertThat(attemptDirectory.resolve("manifest.json")).doesNotExist();
    }

    private static LocalWorkerManifestWriter.WrittenManifest writeDoris(
            LocalWorkerManifestWriter writer, Path attemptDirectory, String contentDigest
    ) throws Exception {
        return writeDoris(writer, attemptDirectory, contentDigest, "DORIS", "doris-poc-events-v1");
    }

    private static LocalWorkerManifestWriter.WrittenManifest writeDoris(
            LocalWorkerManifestWriter writer,
            Path attemptDirectory,
            String contentDigest,
            String storageEngine,
            String storageProfileId
    ) throws Exception {
        return writer.writeManifest(
                attemptDirectory, "task-1", "attempt-1", 7, 1L,
                DORIS_LOCATOR, contentDigest, 14,
                storageEngine, storageProfileId
        );
    }

    private static void assertRejected(
            LocalWorkerManifestWriter writer,
            Path attemptDirectory,
            String storageEngine,
            String storageProfileId
    ) {
        assertThatThrownBy(() -> writeDoris(
                writer, attemptDirectory, CONTENT_DIGEST, storageEngine, storageProfileId
        )).isInstanceOf(IllegalArgumentException.class);
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
