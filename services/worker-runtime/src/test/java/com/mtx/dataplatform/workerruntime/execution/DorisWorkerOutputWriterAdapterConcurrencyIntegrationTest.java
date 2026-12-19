package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 MySQL、真实 Doris 和真实 Manifest 上的 Adapter 并发首次写入。
 * 未设置 DORIS_IT_ENABLED=true 时整个类跳过，不创建 Doris 连接。
 * 首次查询完成后才放行，写后读取不再等待。不删除已有记录或 Manifest。
 */
@EnabledIfEnvironmentVariable(named = "DORIS_IT_ENABLED", matches = "true")
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false",
        "platform.doris.enabled=true",
        "platform.doris.datasource.url=${DORIS_JDBC_URL}",
        "platform.doris.datasource.username=${DORIS_USERNAME}",
        "platform.doris.datasource.password=${DORIS_PASSWORD:}",
        "platform.doris.datasource.connection-timeout=${DORIS_CONNECTION_TIMEOUT:5000}"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DorisWorkerOutputWriterAdapterConcurrencyIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(
            DorisWorkerOutputWriterAdapterConcurrencyIntegrationTest.class);
    private static final String POC_JDBC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String MYSQL_DATABASE = "worker_runtime_test_db";
    private static final String STORAGE_ENGINE = "DORIS";
    private static final String STORAGE_PROFILE_ID = "doris-poc-events-v1";
    // 每次运行的三组身份互相独立；已有数据检查仍禁止覆盖任何历史身份。
    private static final ClaimIdentity SAME = new ClaimIdentity(
            DorisIntegrationTestIdentity.task("dorisadpracesame"),
            DorisIntegrationTestIdentity.attempt("attempt-adp-same-2"), 54, 1);
    private static final String SAME_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-race-same-v1\"}]}";
    private static final ClaimIdentity DIFFERENT = new ClaimIdentity(
            DorisIntegrationTestIdentity.task("dorisadpracediff"),
            DorisIntegrationTestIdentity.attempt("attempt-adp-diff"), 52, 1);
    private static final String LEFT_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-race-left-v1\"}]}";
    private static final String RIGHT_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-race-right-v1\"}]}";
    private static final ClaimIdentity RETRY = new ClaimIdentity(
            DorisIntegrationTestIdentity.task("dorisadpraceretry"),
            DorisIntegrationTestIdentity.attempt("attempt-adp-retry"), 53, 1);
    private static final String RETRY_CONTENT = "{\"rows\":[{\"order_id\":\"adapter-race-retry-v1\"}]}";

    static {
        if ("true".equals(System.getenv("DORIS_IT_ENABLED"))) {
            String url = System.getenv("DORIS_JDBC_URL");
            String username = System.getenv("DORIS_USERNAME");
            if (url == null || url.isBlank() || username == null || username.isBlank()) {
                throw new IllegalStateException("Doris 集成测试缺少 JDBC URL 或用户名，已停止且未连接");
            }
            String withoutQuery = url.split("\\?", 2)[0];
            if (url.indexOf('@') >= 0 || !POC_JDBC_URL.equals(withoutQuery)) {
                throw new IllegalStateException("Doris 连接目标不是既有 POC，已停止且未连接");
            }
        }
    }

    @Autowired
    private DataSource mysql;
    @Autowired
    @Qualifier("dorisDataSource")
    private DataSource doris;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DorisWorkerOutputWriter dorisWriter;
    @Autowired
    private WorkerOutputRegistrationRepository registrations;

    private final ObjectMapper mapper = new ObjectMapper();
    private Path manifestRoot;
    private boolean sameContentPassed;
    private boolean differentContentPassed;

    @BeforeAll
    void confirmTargetsAndExistingIdentities() throws Exception {
        String mysqlUrl = jdbcUrl(mysql);
        String dorisUrl = jdbcUrl(doris);
        assertThat(mysqlUrl).contains("/" + MYSQL_DATABASE);
        assertThat(dorisUrl).doesNotContain("@").startsWith(POC_JDBC_URL);
        assertThat(mysql).isNotSameAs(doris);
        assertDatabase(mysql, MYSQL_DATABASE);
        assertDatabase(doris, "data_platform_poc");
        Path configuredRoot = Path.of(System.getProperty("java.io.tmpdir"),
                "data-platform-doris-adapter-concurrency-it");
        Files.createDirectories(configuredRoot);
        manifestRoot = configuredRoot.toRealPath();
        inspectAbsentOrConsistent(SAME, SAME_CONTENT);
        inspectAbsentOrConsistent(DIFFERENT, LEFT_CONTENT, RIGHT_CONTENT);
        inspectAbsentOrConsistent(RETRY, RETRY_CONTENT);
        log.info("并发集成测试目标已确认，mysqlDatabase={}，dorisTarget=192.168.0.198:9030/data_platform_poc，manifestRoot={}",
                MYSQL_DATABASE, manifestRoot);
    }

    @Test
    @Order(1)
    void sameContentRacersBothSucceedWithOneRowAndOneManifest() throws Exception {
        String existing = inspectAbsentOrConsistent(SAME, SAME_CONTENT);
        FirstReadGate gate = new FirstReadGate(doris, dorisWriter);
        List<CallResult> results = race(gate, SAME, SAME_CONTENT, SAME_CONTENT);
        CallResult left = results.get(0);
        CallResult right = results.get(1);

        assertThat(left.error()).isNull();
        assertThat(right.error()).isNull();
        assertThat(left.artifact()).isEqualTo(right.artifact());
        if (existing == null) {
            assertThat(gate.initialAbsent()).isTrue();
            assertThat(gate.insertCalls()).isBetween(1, 2);
        }
        assertStored(SAME, SAME_CONTENT, left.artifact());
        sameContentPassed = true;
        log.info("测试A mode={} inserts={} initialReadsAbsent={} registrationRows=1 dorisRows=1 artifactEqual=true manifestDigest={} manifest={}",
                existing == null ? "first-write" : "rerun",
                gate.insertCalls(),
                gate.initialAbsent(),
                left.artifact().manifestDigest(),
                Files.readString(SAME.manifestFile(manifestRoot)));
    }

    @Test
    @Order(2)
    void differentContentRaceKeepsOnlyTheRegistrationWinner() throws Exception {
        if (!sameContentPassed) {
            throw new IllegalStateException("测试 A 未通过，已停止且未执行不同内容竞争");
        }
        String existing = inspectAbsentOrConsistent(DIFFERENT, LEFT_CONTENT, RIGHT_CONTENT);
        FirstReadGate gate = new FirstReadGate(doris, dorisWriter);
        List<CallResult> results = race(gate, DIFFERENT, LEFT_CONTENT, RIGHT_CONTENT);
        CallResult winner = results.stream().filter(result -> result.error() == null).findFirst().orElseThrow();
        CallResult loser = results.stream().filter(result -> result.error() != null).findFirst().orElseThrow();
        String winningContent = winner == results.get(0) ? LEFT_CONTENT : RIGHT_CONTENT;
        String losingContent = winningContent.equals(LEFT_CONTENT) ? RIGHT_CONTENT : LEFT_CONTENT;

        assertThat(results.stream().filter(result -> result.error() == null).count()).isEqualTo(1);
        if (existing == null) {
            assertThat(gate.initialAbsent()).isTrue();
            assertThat(loser.error())
                    .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class)
                    .hasMessage("IMMUTABLE_OUTPUT_CONFLICT");
            assertThat(gate.insertCalls()).isEqualTo(1);
        } else {
            assertThat(winningContent).isEqualTo(existing);
            assertThat(loser.error())
                    .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class)
                    .hasMessage("Doris output already exists with different content");
            assertThat(gate.insertCalls()).isZero();
        }
        assertThat(winner.artifact()).isNotNull();
        assertStored(DIFFERENT, winningContent, winner.artifact());
        assertThat(readDorisContents(DIFFERENT)).containsExactly(winningContent);
        assertThat(readDorisContents(DIFFERENT)).doesNotContain(losingContent);
        differentContentPassed = true;
        log.info("测试B mode={} winnerContent={} loserException={} inserts={} registrationRows=1 dorisRows=1 manifestDigest={}",
                existing == null ? "first-write" : "rerun",
                winningContent,
                loser.error().getClass().getSimpleName(),
                gate.insertCalls(),
                winner.artifact().manifestDigest());
    }

    @Test
    @Order(3)
    void retryAfterUnobservedSuccessKeepsTheSamePhysicalResult() throws Exception {
        if (!sameContentPassed || !differentContentPassed) {
            throw new IllegalStateException("测试 A 或 B 未通过，已停止且未执行重试");
        }
        inspectAbsentOrConsistent(RETRY, RETRY_CONTENT);
        DorisWorkerOutputWriterAdapter adapter = adapter(dorisWriter);
        WorkerOutputWriter.OutputArtifact first = adapter.persistForClaim(
                RETRY.taskId(), RETRY.attemptId(), RETRY.fencingToken(), RETRY.claimGeneration(), RETRY_CONTENT);
        // 调用方未观察到 first。下面用相同身份和原文重试。
        WorkerOutputWriter.OutputArtifact retry = adapter.persistForClaim(
                RETRY.taskId(), RETRY.attemptId(), RETRY.fencingToken(), RETRY.claimGeneration(), RETRY_CONTENT);

        assertThat(retry).isEqualTo(first);
        assertStored(RETRY, RETRY_CONTENT, retry);
        log.info("测试C registrationRows=1 dorisRows=1 artifactEqual=true manifestDigest={} manifest={}",
                retry.manifestDigest(), Files.readString(RETRY.manifestFile(manifestRoot)));
    }

    private List<CallResult> race(
            FirstReadGate gate,
            ClaimIdentity identity,
            String leftContent,
            String rightContent
    ) throws Exception {
        DorisWorkerOutputWriterAdapter leftAdapter = adapter(gate);
        DorisWorkerOutputWriterAdapter rightAdapter = adapter(gate);
        ExecutorService pool = Executors.newFixedThreadPool(2, new RaceThreadFactory());
        try {
            Future<CallResult> left = pool.submit(() -> call(leftAdapter, identity, leftContent));
            Future<CallResult> right = pool.submit(() -> call(rightAdapter, identity, rightContent));
            return List.of(left.get(60, TimeUnit.SECONDS), right.get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private DorisWorkerOutputWriterAdapter adapter(DorisWorkerOutputWriter writer) {
        return new DorisWorkerOutputWriterAdapter(
                writer,
                registrations,
                new LocalWorkerManifestWriter(manifestRoot, mapper));
    }

    private static CallResult call(
            DorisWorkerOutputWriterAdapter adapter,
            ClaimIdentity identity,
            String content
    ) {
        try {
            return new CallResult(adapter.persistForClaim(
                    identity.taskId(), identity.attemptId(), identity.fencingToken(), identity.claimGeneration(),
                    content), null);
        } catch (RuntimeException exception) {
            return new CallResult(null, exception);
        }
    }

    private String inspectAbsentOrConsistent(ClaimIdentity identity, String... allowedContents) throws Exception {
        List<RegistrationRow> registrations = readRegistrations(identity);
        List<String> dorisRows = readDorisContents(identity);
        Path manifestFile = identity.manifestFile(manifestRoot);
        boolean manifestExists = Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS);
        if (registrations.isEmpty() && dorisRows.isEmpty() && !manifestExists) {
            return null;
        }
        if (registrations.size() == 1 && dorisRows.size() == 1 && manifestExists
                && matches(identity, registrations.get(0), dorisRows.get(0), manifestFile, allowedContents)) {
            return dorisRows.get(0);
        }
        throw new IllegalStateException("固定测试身份已存在不一致内容，已停止且未覆盖。taskId="
                + identity.taskId()
                + "，registrationRows=" + registrations.size()
                + "，dorisRows=" + dorisRows.size()
                + "，manifestExists=" + manifestExists);
    }

    private boolean matches(
            ClaimIdentity identity,
            RegistrationRow registration,
            String content,
            Path manifestFile,
            String... allowedContents
    ) throws Exception {
        boolean allowed = false;
        for (String candidate : allowedContents) {
            if (candidate.equals(content)) {
                allowed = true;
                break;
            }
        }
        if (!allowed) {
            return false;
        }
        String digest = LocalWorkerOutputWriter.sha256Hex(content.getBytes(StandardCharsets.UTF_8));
        long byteSize = content.getBytes(StandardCharsets.UTF_8).length;
        if (!digest.equals(registration.sha256()) || registration.byteSize() != byteSize) {
            return false;
        }
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        JsonNode manifest = mapper.readTree(manifestBytes);
        JsonNode member = manifest.path("members").get(0);
        return manifest.path("taskId").asText().equals(identity.taskId())
                && manifest.path("attemptId").asText().equals(identity.attemptId())
                && manifest.path("fencingToken").asLong() == identity.fencingToken()
                && manifest.path("claimGeneration").asLong() == identity.claimGeneration()
                && member != null
                && STORAGE_ENGINE.equals(member.path("storageEngine").asText())
                && STORAGE_PROFILE_ID.equals(member.path("storageProfileId").asText())
                && identity.locator().equals(member.path("physicalLocator").asText())
                && digest.equals(member.path("contentDigest").asText())
                && member.path("byteSize").asLong() == byteSize;
    }

    private void assertStored(
            ClaimIdentity identity,
            String content,
            WorkerOutputWriter.OutputArtifact artifact
    ) throws Exception {
        String digest = LocalWorkerOutputWriter.sha256Hex(content.getBytes(StandardCharsets.UTF_8));
        long byteSize = content.getBytes(StandardCharsets.UTF_8).length;
        List<RegistrationRow> registrations = readRegistrations(identity);
        assertThat(registrations).hasSize(1);
        assertThat(registrations.get(0).sha256()).isEqualTo(digest);
        assertThat(registrations.get(0).byteSize()).isEqualTo(byteSize);
        assertThat(readDorisContents(identity)).containsExactly(content);

        Path manifestFile = identity.manifestFile(manifestRoot);
        byte[] manifestBytes = Files.readAllBytes(manifestFile);
        JsonNode manifest = mapper.readTree(manifestBytes);
        JsonNode member = manifest.path("members").get(0);
        assertThat(artifact.outputManifestRef()).isEqualTo(identity.manifestRef());
        assertThat(artifact.resultDigest()).isEqualTo(LocalWorkerOutputWriter.workerResultDigest(
                identity.taskId(), identity.attemptId(), identity.fencingToken(), identity.claimGeneration(), digest));
        assertThat(artifact.manifestDigest()).isEqualTo(LocalWorkerOutputWriter.sha256Hex(manifestBytes));
        assertThat(member.path("storageEngine").asText()).isEqualTo(STORAGE_ENGINE);
        assertThat(member.path("storageProfileId").asText()).isEqualTo(STORAGE_PROFILE_ID);
        assertThat(member.path("physicalLocator").asText()).isEqualTo(identity.locator());
        assertThat(member.path("contentDigest").asText()).isEqualTo(digest);
        assertThat(member.path("byteSize").asLong()).isEqualTo(byteSize);
        assertThat(manifestFile.resolveSibling("output.json")).doesNotExist();
        try (var entries = Files.list(manifestFile.getParent())) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .containsExactly("manifest.json");
        }
    }

    private List<RegistrationRow> readRegistrations(ClaimIdentity identity) {
        return jdbc.query("""
                SELECT content_sha256, content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, (rs, rowNum) -> new RegistrationRow(
                rs.getString("content_sha256"),
                rs.getLong("content_size_bytes")),
                identity.taskId(), identity.attemptId(), identity.fencingToken(), identity.claimGeneration());
    }

    private List<String> readDorisContents(ClaimIdentity identity) throws Exception {
        try (Connection connection = doris.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT output_content
                     FROM data_platform_poc.poc_events
                     WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                     """)) {
            statement.setString(1, identity.taskId());
            statement.setString(2, identity.attemptId());
            statement.setLong(3, identity.fencingToken());
            statement.setLong(4, identity.claimGeneration());
            try (ResultSet rows = statement.executeQuery()) {
                List<String> contents = new ArrayList<>();
                while (rows.next()) {
                    contents.add(rows.getString("output_content"));
                }
                return contents;
            }
        }
    }

    private static void assertDatabase(DataSource dataSource, String database) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT DATABASE()")) {
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(database);
            }
        }
    }

    private static String jdbcUrl(DataSource dataSource) {
        if (dataSource instanceof HikariDataSource hikari) {
            return hikari.getJdbcUrl();
        }
        throw new IllegalStateException("数据源不是 HikariDataSource");
    }

    private record ClaimIdentity(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        private String locator() {
            return "doris://data_platform_poc/poc_events/" + taskId + "/" + attemptId + "/"
                    + fencingToken + "/" + claimGeneration;
        }

        private String manifestRef() {
            return "localmanifest://" + taskId + "/" + attemptId + "/"
                    + fencingToken + "/" + claimGeneration + "/manifest.json";
        }

        private Path manifestFile(Path root) {
            return root.resolve(taskId).resolve(attemptId)
                    .resolve(Long.toString(fencingToken))
                    .resolve(Long.toString(claimGeneration))
                    .resolve("manifest.json");
        }
    }

    private record RegistrationRow(String sha256, long byteSize) {
    }

    private record CallResult(WorkerOutputWriter.OutputArtifact artifact, RuntimeException error) {
    }

    /**
     * 只拦截每个线程的首次查询。真实查询返回后，两个线程都到齐才继续。
     * INSERT 和写后读取直接委托真实 Writer。
     */
    private static final class FirstReadGate extends DorisWorkerOutputWriter {
        private final DorisWorkerOutputWriter delegate;
        private final CyclicBarrier bothInitialReadsObserved = new CyclicBarrier(2);
        private final AtomicInteger readCalls = new AtomicInteger();
        private final AtomicInteger insertCalls = new AtomicInteger();
        private final List<Boolean> initialPresent = new ArrayList<>();

        private FirstReadGate(DataSource dataSource, DorisWorkerOutputWriter delegate) {
            super(dataSource);
            this.delegate = delegate;
        }

        @Override
        public OutputRead readOutputContent(
                String taskId,
                String attemptId,
                long fencingToken,
                long claimGeneration
        ) {
            if (readCalls.incrementAndGet() <= 2) {
                OutputRead result = delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
                synchronized (initialPresent) {
                    initialPresent.add(result.present());
                }
                try {
                    bothInitialReadsObserved.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("DORIS_INITIAL_READ_GATE_INTERRUPTED", exception);
                } catch (BrokenBarrierException | TimeoutException exception) {
                    throw new IllegalStateException("DORIS_INITIAL_READ_GATE_FAILED", exception);
                }
                return result;
            }
            return delegate.readOutputContent(taskId, attemptId, fencingToken, claimGeneration);
        }

        @Override
        public PhysicalOutput write(
                String taskId,
                String attemptId,
                long fencingToken,
                long claimGeneration,
                String outputContent
        ) {
            insertCalls.incrementAndGet();
            return delegate.write(taskId, attemptId, fencingToken, claimGeneration, outputContent);
        }

        private int insertCalls() {
            return insertCalls.get();
        }

        private boolean initialAbsent() {
            synchronized (initialPresent) {
                return initialPresent.size() == 2 && initialPresent.stream().noneMatch(present -> present);
            }
        }
    }

    private static final class RaceThreadFactory implements java.util.concurrent.ThreadFactory {
        private final AtomicInteger sequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "doris-adapter-race-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
