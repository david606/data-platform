package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.DisableWorkerRunner;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 两个线程都在 Doris 查询里会合后才继续，因此两边都先观察到无记录。
 * 使用真实 MySQL 登记和真实适配器。Doris 只有测试替身。本测试不删除登记行。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class DorisWorkerOutputWriterAdapterConcurrencyTest implements DisableWorkerRunner {

    private static final String ATTEMPT_ID = "attempt-1";
    private static final long FENCING_TOKEN = 7;
    private static final long CLAIM_GENERATION = 1;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private WorkerOutputRegistrationRepository registrations;

    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void concurrentSameContentKeepsOneRegistrationAndMayInsertDorisTwice() throws Exception {
        String taskId = taskId("same");
        String content = "{\"rows\":[{\"order_id\":\"同文\"}]}";
        GatedDorisWriter doris = new GatedDorisWriter();
        DorisWorkerOutputWriterAdapter adapter = adapter(doris);

        List<CallResult> results = race(adapter, taskId, content, content);

        assertThat(results).allSatisfy(result -> assertThat(result.error()).isNull());
        assertThat(results.get(0).artifact()).isEqualTo(results.get(1).artifact());
        assertThat(doris.initialReads.get()).isEqualTo(2);
        assertThat(doris.confirmationReads.get()).isEqualTo(2);
        assertThat(doris.writes).containsOnly(content);
        assertThat(doris.writes).hasSize(2);
        assertRegistration(taskId, content);
        assertManifest(taskId, results.get(0).artifact(), content);
    }

    @Test
    void concurrentDifferentContentKeepsOnlyTheWinningRegistration() throws Exception {
        String taskId = taskId("diff");
        String left = "{\"rows\":[{\"order_id\":\"甲\"}]}";
        String right = "{\"rows\":[{\"order_id\":\"乙\"}]}";
        GatedDorisWriter doris = new GatedDorisWriter();
        DorisWorkerOutputWriterAdapter adapter = adapter(doris);

        List<CallResult> results = race(adapter, taskId, left, right);

        CallResult winner = results.stream().filter(result -> result.error() == null).findFirst().orElseThrow();
        CallResult loser = results.stream().filter(result -> result.error() != null).findFirst().orElseThrow();
        assertThat(loser.error()).isInstanceOf(
                WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);
        assertThat(loser.error()).hasMessage("IMMUTABLE_OUTPUT_CONFLICT");
        assertThat(loser.artifact()).isNull();
        String winningContent = storedContent(taskId, left, right);
        assertThat(winner.artifact()).isNotNull();
        assertThat(doris.initialReads.get()).isEqualTo(2);
        assertThat(doris.confirmationReads.get()).isEqualTo(1);
        assertThat(doris.writes).containsExactly(winningContent);
        assertRegistration(taskId, winningContent);
        assertManifest(taskId, winner.artifact(), winningContent);
    }

    private DorisWorkerOutputWriterAdapter adapter(GatedDorisWriter doris) throws Exception {
        return new DorisWorkerOutputWriterAdapter(
                doris.writer,
                registrations,
                new LocalWorkerManifestWriter(tempDir.toRealPath(), mapper));
    }

    private List<CallResult> race(
            DorisWorkerOutputWriterAdapter adapter,
            String taskId,
            String left,
            String right
    ) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<CallResult> first = pool.submit(() -> call(adapter, taskId, left));
            Future<CallResult> second = pool.submit(() -> call(adapter, taskId, right));
            return List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private CallResult call(DorisWorkerOutputWriterAdapter adapter, String taskId, String content) {
        try {
            return new CallResult(
                    adapter.persistForClaim(taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, content),
                    null);
        } catch (RuntimeException exception) {
            return new CallResult(null, exception);
        }
    }

    private void assertRegistration(String taskId, String content) throws Exception {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Integer.class, taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        String digest = jdbc.queryForObject("""
                SELECT content_sha256
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, String.class, taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        Long size = jdbc.queryForObject("""
                SELECT content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Long.class, taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        assertThat(count).isEqualTo(1);
        assertThat(digest).isEqualTo(sha256(bytes));
        assertThat(size).isEqualTo(bytes.length);
    }

    private String storedContent(String taskId, String left, String right) throws Exception {
        String digest = jdbc.queryForObject("""
                SELECT content_sha256
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, String.class, taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        if (digest.equals(sha256(left.getBytes(StandardCharsets.UTF_8)))) {
            return left;
        }
        if (digest.equals(sha256(right.getBytes(StandardCharsets.UTF_8)))) {
            return right;
        }
        throw new AssertionError("registered digest does not match either racer");
    }

    private void assertManifest(
            String taskId,
            WorkerOutputWriter.OutputArtifact artifact,
            String content
    ) throws Exception {
        Path attemptDirectory = tempDir.toRealPath()
                .resolve(taskId).resolve(ATTEMPT_ID).resolve(Long.toString(FENCING_TOKEN))
                .resolve(Long.toString(CLAIM_GENERATION));
        Path manifestFile = attemptDirectory.resolve("manifest.json");
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        String contentDigest = sha256(contentBytes);
        JsonNode member = mapper.readTree(manifestBytes).path("members").get(0);
        assertThat(artifact.outputManifestRef()).isEqualTo(
                "localmanifest://" + taskId + "/" + ATTEMPT_ID + "/" + FENCING_TOKEN + "/"
                        + CLAIM_GENERATION + "/manifest.json");
        assertThat(artifact.manifestDigest()).isEqualTo(sha256(manifestBytes));
        assertThat(artifact.resultDigest()).isEqualTo(LocalWorkerOutputWriter.workerResultDigest(
                taskId, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, contentDigest));
        assertThat(member.path("storageEngine").asText()).isEqualTo("DORIS");
        assertThat(member.path("storageProfileId").asText()).isEqualTo("doris-poc-events-v1");
        assertThat(member.path("physicalLocator").asText()).isEqualTo(
                "doris://data_platform_poc/poc_events/" + taskId + "/" + ATTEMPT_ID + "/"
                        + FENCING_TOKEN + "/" + CLAIM_GENERATION);
        assertThat(member.path("contentDigest").asText()).isEqualTo(contentDigest);
        assertThat(member.path("byteSize").asLong()).isEqualTo(contentBytes.length);
        assertThat(member.path("rowCount").asLong(-1)).isEqualTo(1);
        assertThat(attemptDirectory.resolve("output.json")).doesNotExist();
        assertThat(attemptDirectory.resolve("objects")).doesNotExist();
        try (var entries = Files.list(attemptDirectory)) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .containsExactly("manifest.json");
        }
    }

    private static String taskId(String label) {
        return "dorisrace" + label + UUID.randomUUID().toString().replace("-", "");
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private record CallResult(WorkerOutputWriter.OutputArtifact artifact, RuntimeException error) {
    }

    /**
     * 写前查询在返回前等待另一个线程也进入查询。两边都确定返回无记录后，才允许继续登记。
     * INSERT 之后的确认读取不再过闸，直接返回本次替身已经记下的原文。
     */
    private static final class GatedDorisWriter {
        private final DorisWorkerOutputWriter writer = mock(DorisWorkerOutputWriter.class);
        private final CyclicBarrier bothReadsObservedAbsence = new CyclicBarrier(2);
        private final AtomicInteger initialReads = new AtomicInteger();
        private final AtomicInteger confirmationReads = new AtomicInteger();
        private final AtomicReference<String> physicalContent = new AtomicReference<>();
        private final List<String> writes = new ArrayList<>();

        private GatedDorisWriter() {
            when(writer.readOutputContent(anyString(), anyString(), anyLong(), anyLong()))
                    .thenAnswer(invocation -> {
                        String stored = physicalContent.get();
                        if (stored != null) {
                            confirmationReads.incrementAndGet();
                            return DorisWorkerOutputWriter.OutputRead.found(stored);
                        }
                        initialReads.incrementAndGet();
                        bothReadsObservedAbsence.await(10, TimeUnit.SECONDS);
                        if (initialReads.get() != 2) {
                            throw new IllegalStateException("DORIS_RACE_GATE_OPENED_EARLY");
                        }
                        return DorisWorkerOutputWriter.OutputRead.notFound();
                    });
            when(writer.write(anyString(), anyString(), anyLong(), anyLong(), anyString()))
                    .thenAnswer(invocation -> {
                        if (initialReads.get() != 2) {
                            throw new IllegalStateException("DORIS_WRITE_BEFORE_BOTH_READS");
                        }
                        String content = invocation.getArgument(4);
                        synchronized (writes) {
                            writes.add(content);
                            physicalContent.set(content);
                        }
                        return new DorisWorkerOutputWriter.PhysicalOutput("doris://unused", "unused", 1);
                    });
        }
    }
}
