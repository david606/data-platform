package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessResourceFailureException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Doris 输出适配器只通过替身编排写前读取、登记、INSERT 和写后读取确认。
 * Manifest 使用真实本地写入器，不连接 Doris。
 */
class DorisWorkerOutputWriterAdapterTest {

    private static final String TASK_ID = "task-1";
    private static final String ATTEMPT_ID = "attempt-1";
    private static final long FENCING_TOKEN = 7;
    private static final long CLAIM_GENERATION = 1;
    private static final String CONTENT = "{\"rows\":[{\"order_id\":\"generation-one\"}]}";
    private static final String RESULT_DIGEST =
            "70dc4dce27b67377cc0687fad96a060dbd1f7ea14e2667a937307961b9bc0b42";
    private static final String DORIS_MANIFEST =
            "{\"manifestId\":\"616e2fbfe0b48c79592aa0209a2a5df7\",\"manifestVersion\":\"2\","
                    + "\"taskId\":\"task-1\",\"attemptId\":\"attempt-1\",\"fencingToken\":7,\"claimGeneration\":1,"
                    + "\"members\":[{\"objectKey\":\"output.json\",\"logicalObjectId\":\"worker-output\","
                    + "\"objectKind\":\"OBJECT\",\"storageEngine\":\"DORIS\","
                    + "\"storageProfileId\":\"doris-poc-events-v1\","
                    + "\"physicalLocator\":\"doris://data_platform_poc/poc_events/task-1/attempt-1/7/1\","
                    + "\"physicalObjectVersion\":\"sha256:533722599257aadac370a1a47a17a60cba8f9613a544662bcdcd8190400acb34\","
                    + "\"schemaDigest\":\"fbedd0a546d42914c3aba5c046c2b4e24c33a7e04d1b9df5a8f486df45dc991c\","
                    + "\"contentDigest\":\"533722599257aadac370a1a47a17a60cba8f9613a544662bcdcd8190400acb34\","
                    + "\"rowCount\":1,\"byteSize\":40}]}";

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<String> storedContent = new AtomicReference<>();
    private final AtomicBoolean registrationReturned = new AtomicBoolean();
    private final AtomicBoolean manifestExistedBeforeInsert = new AtomicBoolean();
    private final List<String> readPhases = new ArrayList<>();

    private DorisWorkerOutputWriter dorisWriter;
    private WorkerOutputRegistrationRepository registrationRepository;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path root;

    @BeforeEach
    void setUp() throws Exception {
        root = tempDir.toRealPath();
        dorisWriter = mock(DorisWorkerOutputWriter.class);
        registrationRepository = mock(WorkerOutputRegistrationRepository.class);
        adapter = new DorisWorkerOutputWriterAdapter(
                dorisWriter,
                registrationRepository,
                new LocalWorkerManifestWriter(root, mapper)
        );
        when(dorisWriter.readOutputContent(anyString(), anyString(), anyLong(), anyLong()))
                .thenAnswer(invocation -> {
                    String stored = storedContent.get();
                    readPhases.add(stored == null ? "absent" : stored);
                    return stored == null
                            ? DorisWorkerOutputWriter.OutputRead.notFound()
                            : DorisWorkerOutputWriter.OutputRead.found(stored);
                });
        when(dorisWriter.write(anyString(), anyString(), anyLong(), anyLong(), anyString()))
                .thenAnswer(invocation -> {
                    assertThat(registrationReturned).isTrue();
                    manifestExistedBeforeInsert.set(Files.exists(manifestFile()));
                    storedContent.set(invocation.getArgument(4));
                    return new DorisWorkerOutputWriter.PhysicalOutput("doris://unused", "unused", 14);
                });
        when(registrationRepository.register(anyString(), anyString(), anyLong(), anyLong(), anyString()))
                .thenAnswer(invocation -> {
                    registrationReturned.set(true);
                    return new WorkerOutputRegistrationRepository.OutputRegistration("registered", 14, true);
                });
    }

    @Test
    void insertsOnceAndWritesDorisManifestWhenThePhysicalRowIsAbsent() throws Exception {
        WorkerOutputWriter.OutputArtifact artifact = persist(CONTENT);

        assertThat(artifact.outputManifestRef())
                .isEqualTo("localmanifest://task-1/attempt-1/7/1/manifest.json");
        assertThat(artifact.resultDigest()).isEqualTo(RESULT_DIGEST);
        assertThat(artifact.resultDigest()).isEqualTo(LocalWorkerOutputWriter.workerResultDigest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest()));
        byte[] manifestBytes = Files.readAllBytes(manifestFile());
        assertThat(new String(manifestBytes, StandardCharsets.UTF_8)).isEqualTo(DORIS_MANIFEST);
        assertThat(artifact.manifestDigest()).isEqualTo(sha256(manifestBytes));
        JsonNode member = mapper.readTree(manifestBytes).path("members").get(0);
        assertThat(member.path("storageEngine").asText()).isEqualTo("DORIS");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-poc-events-v1");
        assertThat(member.path("physicalLocator").asText())
                .isEqualTo("doris://data_platform_poc/poc_events/task-1/attempt-1/7/1");
        assertThat(member.path("rowCount").asLong(-1)).isEqualTo(1);
        assertThat(member.path("schemaDigest").asText()).isEqualTo(PocReadModel.workerOutputSchemaDigestV2());
        assertThat(manifestExistedBeforeInsert).isFalse();
        assertOnlyManifestFile();
        assertThat(readPhases).containsExactly("absent", CONTENT);

        var order = inOrder(dorisWriter, registrationRepository);
        order.verify(dorisWriter).readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        order.verify(registrationRepository)
                .register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        order.verify(dorisWriter).write(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        order.verify(dorisWriter).readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
    }

    @Test
    void skipsInsertWhenDorisAlreadyHasTheSameContent() throws Exception {
        storedContent.set(CONTENT);

        WorkerOutputWriter.OutputArtifact artifact = persist(CONTENT);

        assertThat(artifact.resultDigest()).isEqualTo(RESULT_DIGEST);
        assertThat(Files.readString(manifestFile())).isEqualTo(DORIS_MANIFEST);
        assertOnlyManifestFile();
        assertThat(readPhases).containsExactly(CONTENT);
        verify(registrationRepository).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        verify(dorisWriter, times(1))
                .readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        verify(dorisWriter, never()).write(anyString(), anyString(), anyLong(), anyLong(), anyString());
    }

    @Test
    void rejectsDifferentExistingDorisContentBeforeRegistration() {
        storedContent.set("different-content");

        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class)
                .hasMessage("Doris output already exists with different content");
        assertThat(readPhases).containsExactly("different-content");
        verify(dorisWriter, times(1))
                .readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        verify(registrationRepository, never())
                .register(anyString(), anyString(), anyLong(), anyLong(), anyString());
        verify(dorisWriter, never()).write(anyString(), anyString(), anyLong(), anyLong(), anyString());
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void doesNotInsertOrWriteManifestWhenRegistrationConflicts() {
        doThrow(new WorkerOutputRegistrationRepository.ImmutableOutputConflictException())
                .when(registrationRepository)
                .register(anyString(), anyString(), anyLong(), anyLong(), anyString());

        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class)
                .hasMessage("IMMUTABLE_OUTPUT_CONFLICT");
        verify(dorisWriter, never()).write(anyString(), anyString(), anyLong(), anyLong(), anyString());
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void propagatesInsertFailureWhenReadBackFindsNoRow() {
        DataAccessResourceFailureException insertFailure =
                new DataAccessResourceFailureException("insert failed");
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                DorisWorkerOutputWriter.OutputRead::notFound);
        failInsert(insertFailure);

        assertThatThrownBy(() -> persist(CONTENT)).isSameAs(insertFailure);
        assertThat(insertFailure.getSuppressed()).isEmpty();
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        verify(registrationRepository).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void doesNotWriteManifestWhenInsertReturnsButReadBackFindsNoRow() {
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                DorisWorkerOutputWriter.OutputRead::notFound);

        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputStorageException.class)
                .hasMessage("Doris insert returned but the physical row was not confirmed")
                .satisfies(exception -> assertThat(exception.getSuppressed()).isEmpty());
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void rejectsWhenInsertReturnsButReadBackFindsDifferentContent() {
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> DorisWorkerOutputWriter.OutputRead.found("different-content"));

        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class)
                .hasMessage("Doris physical read-back content differs from this output")
                .satisfies(exception -> {
                    assertThat(exception.getCause()).isNull();
                    assertThat(exception.getSuppressed()).isEmpty();
                });
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void doesNotWriteManifestWhenInsertReturnsButReadBackFails() {
        DataAccessResourceFailureException readFailure =
                new DataAccessResourceFailureException("read failed");
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> {
                    throw readFailure;
                });

        assertThatThrownBy(() -> persist(CONTENT)).isSameAs(readFailure);
        assertThat(readFailure.getSuppressed()).isEmpty();
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void doesNotWriteManifestWhenInsertReturnsButReadBackIsAmbiguous() {
        DorisWorkerOutputWriter.AmbiguousOutputException ambiguous =
                new DorisWorkerOutputWriter.AmbiguousOutputException();
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> {
                    throw ambiguous;
                });

        assertThatThrownBy(() -> persist(CONTENT))
                .isSameAs(ambiguous)
                .hasMessage("DORIS_OUTPUT_RESULT_AMBIGUOUS");
        assertThat(ambiguous.getSuppressed()).isEmpty();
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void writesManifestWhenInsertFailsButReadBackConfirmsTheSameContent() throws Exception {
        DataAccessResourceFailureException insertFailure =
                new DataAccessResourceFailureException("insert failed");
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> DorisWorkerOutputWriter.OutputRead.found(CONTENT));
        failInsert(insertFailure);

        WorkerOutputWriter.OutputArtifact artifact = persist(CONTENT);

        assertThat(artifact.resultDigest()).isEqualTo(RESULT_DIGEST);
        assertThat(Files.readString(manifestFile())).isEqualTo(DORIS_MANIFEST);
        assertOnlyManifestFile();
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
    }

    @Test
    void rejectsWhenInsertFailsAndReadBackFindsDifferentContent() {
        DataAccessResourceFailureException insertFailure =
                new DataAccessResourceFailureException("insert failed");
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> DorisWorkerOutputWriter.OutputRead.found("different-content"));
        failInsert(insertFailure);

        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class)
                .hasMessage("Doris physical read-back content differs from this output")
                .satisfies(exception -> {
                    assertThat(exception.getCause()).isNull();
                    assertThat(exception.getSuppressed()).containsExactly(insertFailure);
                });
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void propagatesInsertFailureWhenReadBackFails() {
        DataAccessResourceFailureException insertFailure =
                new DataAccessResourceFailureException("insert failed");
        DataAccessResourceFailureException readFailure =
                new DataAccessResourceFailureException("read failed");
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> {
                    throw readFailure;
                });
        failInsert(insertFailure);

        assertThatThrownBy(() -> persist(CONTENT)).isSameAs(insertFailure);
        assertThat(insertFailure.getCause()).isNull();
        assertThat(insertFailure.getSuppressed()).containsExactly(readFailure);
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void propagatesAmbiguousReadBackWhenInsertFails() {
        DataAccessResourceFailureException insertFailure =
                new DataAccessResourceFailureException("insert failed");
        DorisWorkerOutputWriter.AmbiguousOutputException ambiguous =
                new DorisWorkerOutputWriter.AmbiguousOutputException();
        AtomicInteger reads = stubInitialReadThen(
                DorisWorkerOutputWriter.OutputRead.notFound(),
                () -> {
                    throw ambiguous;
                });
        failInsert(insertFailure);

        assertThatThrownBy(() -> persist(CONTENT))
                .isSameAs(ambiguous)
                .hasMessage("DORIS_OUTPUT_RESULT_AMBIGUOUS");
        assertThat(ambiguous.getSuppressed()).containsExactly(insertFailure);
        assertThat(reads).hasValue(2);
        assertReadBackOrder();
        assertThat(attemptDirectory()).doesNotExist();
    }

    @Test
    void doesNotInsertAgainWhenManifestFailsAfterThePhysicalRowIsWritten() throws Exception {
        Files.createDirectories(attemptDirectory());
        Files.writeString(manifestFile(), "{\"different\":true}");

        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThatThrownBy(() -> persist(CONTENT))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);

        verify(dorisWriter, times(1)).write(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        verify(registrationRepository, times(2))
                .register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        assertThat(Files.readString(manifestFile())).isEqualTo("{\"different\":true}");
        assertThat(attemptDirectory().resolve("output.json")).doesNotExist();
        assertThat(attemptDirectory().resolve("objects")).doesNotExist();
    }

    @Test
    void doesNotRegisterWhenTheDorisReadFails() {
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("select failed");
        doThrow(failure).when(dorisWriter)
                .readOutputContent(anyString(), anyString(), anyLong(), anyLong());

        assertThatThrownBy(() -> persist(CONTENT)).isSameAs(failure);
        verify(registrationRepository, never())
                .register(anyString(), anyString(), anyLong(), anyLong(), anyString());
        verify(dorisWriter, never()).write(anyString(), anyString(), anyLong(), anyLong(), anyString());
        assertThat(root.resolve(TASK_ID)).doesNotExist();
    }

    @Test
    void stillRegistersWhenDorisAlreadyHasTheSameContent() {
        storedContent.set(CONTENT);

        persist(CONTENT);

        assertThat(readPhases).containsExactly(CONTENT);
        verify(dorisWriter, times(1))
                .readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        verify(registrationRepository).register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        verify(dorisWriter, never()).write(anyString(), anyString(), anyLong(), anyLong(), anyString());
    }

    @Test
    void returnsTheSameArtifactWhenTheSameContentIsRetried() throws Exception {
        WorkerOutputWriter.OutputArtifact first = persist(CONTENT);
        WorkerOutputWriter.OutputArtifact retry = persist(CONTENT);

        assertThat(retry).isEqualTo(first);
        assertThat(Files.readString(manifestFile())).isEqualTo(DORIS_MANIFEST);
        assertThat(readPhases).containsExactly("absent", CONTENT, CONTENT);
        verify(dorisWriter, times(1)).write(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        verify(registrationRepository, times(2))
                .register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        assertOnlyManifestFile();
    }

    @Test
    void doesNotOverwriteAnExistingDorisRowWithDifferentContent() throws Exception {
        persist(CONTENT);
        byte[] manifestBytes = Files.readAllBytes(manifestFile());

        assertThatThrownBy(() -> persist("{\"rows\":[{\"order_id\":\"generation-two\"}]}"))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThat(Files.readAllBytes(manifestFile())).isEqualTo(manifestBytes);
        assertThat(readPhases).containsExactly("absent", CONTENT, CONTENT);
        verify(dorisWriter, times(1)).write(anyString(), anyString(), anyLong(), anyLong(), eq(CONTENT));
        verify(dorisWriter, never()).write(anyString(), anyString(), anyLong(), anyLong(), eq("{\"rows\":[{\"order_id\":\"generation-two\"}]}"));
        verify(registrationRepository, never())
                .register(anyString(), anyString(), anyLong(), anyLong(), eq("{\"rows\":[{\"order_id\":\"generation-two\"}]}"));
        assertOnlyManifestFile();
    }

    /**
     * 第 1 次调用是写前读取，第 2 次是写后确认。Supplier 只在写后确认时执行。
     */
    private AtomicInteger stubInitialReadThen(
            DorisWorkerOutputWriter.OutputRead initial,
            Supplier<DorisWorkerOutputWriter.OutputRead> readBack
    ) {
        AtomicInteger reads = new AtomicInteger();
        when(dorisWriter.readOutputContent(anyString(), anyString(), anyLong(), anyLong()))
                .thenAnswer(invocation -> {
                    int call = reads.incrementAndGet();
                    if (call == 1) {
                        return initial;
                    }
                    if (call == 2) {
                        return readBack.get();
                    }
                    throw new AssertionError("unexpected Doris read #" + call);
                });
        return reads;
    }

    @Test
    void contractViolationsCauseNoDorisReadRegistrationInsertOrManifest() throws Exception {
        for (String invalid : new String[]{
                "mock-executor-output", "[]", "{\"rows\":null}", "{\"rows\":[null]}",
                "{\"rows\":[{\"order_id\":\"\"}]}", "{\"rows\":[{\"order_id\":7}]}",
                "{\"rows\":[{\"x\":1}]}", "\uFEFF{\"rows\":[]}", "{\"rows\":[\"\uD800\"]}"
        }) {
            assertThatThrownBy(() -> persist(invalid))
                    .isInstanceOf(WorkerOutputContentContract.WorkerOutputContentException.class);
        }
        assertThatThrownBy(() -> persist("")).isInstanceOf(IllegalArgumentException.class);

        org.mockito.Mockito.verifyNoInteractions(dorisWriter, registrationRepository);
        assertThat(attemptDirectory()).doesNotExist();
        assertThat(readPhases).isEmpty();
    }

    @Test
    void emptyRowsAreAcceptedWithZeroRowCountInTheManifest() throws Exception {
        persist("{\"rows\":[]}");

        JsonNode member = mapper.readTree(Files.readAllBytes(manifestFile())).path("members").get(0);
        assertThat(member.path("rowCount").asLong(-1)).isZero();
        assertThat(member.path("schemaDigest").asText()).isEqualTo(PocReadModel.workerOutputSchemaDigestV2());
        assertThat(member.path("byteSize").asLong()).isEqualTo("{\"rows\":[]}".length());
    }

    private void failInsert(RuntimeException failure) {
        doAnswer(invocation -> {
            assertThat(registrationReturned).isTrue();
            assertThat(Files.exists(manifestFile())).isFalse();
            throw failure;
        }).when(dorisWriter).write(anyString(), anyString(), anyLong(), anyLong(), anyString());
    }

    private void assertReadBackOrder() {
        var order = inOrder(dorisWriter, registrationRepository);
        order.verify(dorisWriter).readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        order.verify(registrationRepository)
                .register(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        order.verify(dorisWriter).write(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, CONTENT);
        order.verify(dorisWriter).readOutputContent(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
    }

    private WorkerOutputWriter.OutputArtifact persist(String content) {
        return adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, content);
    }

    private Path attemptDirectory() {
        return root.resolve("task-1/attempt-1/7/1");
    }

    private Path manifestFile() {
        return attemptDirectory().resolve("manifest.json");
    }

    private void assertOnlyManifestFile() throws Exception {
        assertThat(attemptDirectory().resolve("objects")).doesNotExist();
        assertThat(attemptDirectory().resolve("output.json")).doesNotExist();
        try (var entries = Files.list(attemptDirectory())) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .containsExactly("manifest.json");
        }
    }

    private static String contentDigest() throws Exception {
        return sha256(CONTENT.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
