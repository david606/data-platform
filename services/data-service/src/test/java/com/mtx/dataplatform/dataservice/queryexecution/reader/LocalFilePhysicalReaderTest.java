package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalFilePhysicalReaderTest {

    @TempDir
    Path root;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsTheSameManifestObjectAndAppliesQueryProjection() throws Exception {
        byte[] bytes = """
                {"rows":[{"order_id":"ORDER-POC-001"},{"order_id":"ORDER-POC-002"}]}
                """.getBytes(StandardCharsets.UTF_8);
        Path output = root.resolve("task-1/attempt-1/7/1/objects/output.json");
        Files.createDirectories(output.getParent());
        Files.write(output, bytes);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));

        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);
        QueryPlanner.LogicalQueryPlan plan = plan(new QueryPlanner.PhysicalMember(
                "output.json", "OBJECT", "localobject://task-1/attempt-1/7/1/objects/output.json",
                "sha256:" + digest, "a".repeat(64), digest, null, (long) bytes.length,
                "LOCAL_FILE", "local-worker-output-v1"));

        PhysicalReadResult result = reader.read(plan,
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(2);
        assertThat(result.rows()).containsExactly(
                Map.of("field.order-id", "ORDER-POC-001"),
                Map.of("field.order-id", "ORDER-POC-002"));
    }

    @Test
    void readsVersionedOrderOutputWithScalarMetadataAndRowsArray() throws Exception {
        byte[] bytes = """
                {"output_type":"ODS_ORDER_POC_V1","rows":[{"order_id":"ORDER-REAL-001","input_ref":"ingestion-record/1/raw-payload"}]}
                """.getBytes(StandardCharsets.UTF_8);
        Path output = root.resolve("task-2/attempt-1/9/1/objects/output.json");
        Files.createDirectories(output.getParent());
        Files.write(output, bytes);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));

        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);
        QueryPlanner.LogicalQueryPlan plan = plan(new QueryPlanner.PhysicalMember(
                "output.json", "OBJECT", "localobject://task-2/attempt-1/9/1/objects/output.json",
                "sha256:" + digest, "a".repeat(64), digest, null, (long) bytes.length,
                "LOCAL_FILE", "local-worker-output-v1"));

        PhysicalReadResult result = reader.read(plan,
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        assertThat(result.rows()).containsExactly(Map.of("field.order-id", "ORDER-REAL-001"));
    }

    @Test
    void rejectsContentDigestMismatchBeforeReturningRows() throws Exception {
        byte[] bytes = "{\"rows\":[{\"order_id\":\"ORDER-1\"}]}".getBytes(StandardCharsets.UTF_8);
        Path output = root.resolve("task-1/attempt-1/7/objects/output.json");
        Files.createDirectories(output.getParent());
        Files.write(output, bytes);

        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);
        QueryPlanner.LogicalQueryPlan plan = plan(new QueryPlanner.PhysicalMember(
                "output.json", "OBJECT", "localobject://task-1/attempt-1/7/objects/output.json",
                "sha256:" + "0".repeat(64), "a".repeat(64), "0".repeat(64), null, (long) bytes.length,
                "LOCAL_FILE", "local-worker-output-v1"));

        assertThatThrownBy(() -> reader.read(plan,
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void readsWorkerOutputV2ThroughTheSharedContractIncludingEmptyRowsAndUnknownFields() throws Exception {
        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);

        PhysicalReadResult withRows = reader.read(plan(v2Member(
                "task-1", "{\"rows\":[{\"order_id\":\"A-1\",\"extra\":true}],\"note\":1}", 1L)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext());
        assertThat(withRows.rows()).containsExactly(Map.of("field.order-id", "A-1"));

        PhysicalReadResult empty = reader.read(plan(v2Member("task-2", "{\"rows\":[]}", 0L)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext());
        assertThat(empty.totalRows()).isZero();
    }

    @Test
    void rejectsWorkerOutputV2ContentViolationsWithStableSharedCodes() throws Exception {
        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);
        Map<String, String> cases = new java.util.LinkedHashMap<>();
        cases.put("not json", "WORKER_OUTPUT_JSON_INVALID");
        cases.put("[]", "WORKER_OUTPUT_ROOT_INVALID");
        cases.put("{}", "WORKER_OUTPUT_ROWS_REQUIRED");
        cases.put("{\"rows\":[\"x\"]}", "WORKER_OUTPUT_ROW_INVALID");
        cases.put("{\"rows\":[{}]}", "WORKER_OUTPUT_ORDER_ID_MISSING");
        cases.put("{\"rows\":[{\"order_id\":null}]}", "WORKER_OUTPUT_ORDER_ID_NULL");
        cases.put("{\"rows\":[{\"order_id\":true}]}", "WORKER_OUTPUT_ORDER_ID_TYPE_INVALID");
        cases.put("{\"rows\":[{\"order_id\":\"\\t\"}]}", "WORKER_OUTPUT_ORDER_ID_BLANK");
        cases.put("\uFEFF{\"rows\":[]}", "WORKER_OUTPUT_JSON_INVALID");
        int index = 0;
        for (var entry : cases.entrySet()) {
            QueryPlanner.PhysicalMember member = v2Member("case-" + index++, entry.getKey(), 1L);
            assertThatThrownBy(() -> reader.read(plan(member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                    .as(entry.getKey())
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage(entry.getValue());
        }
    }

    @Test
    void rejectsInvalidUtf8AndRowCountDriftForWorkerOutputV2() throws Exception {
        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);
        byte[] invalid = {'{', '"', 'r', (byte) 0xC3, (byte) 0x28, '}'};
        assertThatThrownBy(() -> reader.read(plan(v2Member("utf8", invalid, 1L)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("WORKER_OUTPUT_UTF8_INVALID");

        String content = "{\"rows\":[{\"order_id\":\"A-1\"}]}";
        for (Long declared : new Long[] {3L, null}) {
            QueryPlanner.PhysicalMember member = v2Member("drift-" + declared, content, declared);
            assertThatThrownBy(() -> reader.read(plan(member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("WORKER_OUTPUT_ROW_COUNT_MISMATCH");
        }
    }

    @Test
    void v1OpaqueOrNonRowsContentIsNotQueryableAndIsNeverReadAsEmpty() throws Exception {
        LocalFilePhysicalReader reader = new LocalFilePhysicalReader(root.toString(), mapper);
        int index = 0;
        for (String content : List.of("mock-executor-output", "{}", "[]", "{\"rows\":{}}", "{\"rows\":[1]}")) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            String task = "legacy-" + index++;
            Path output = root.resolve(task + "/attempt-1/7/1/objects/output.json");
            Files.createDirectories(output.getParent());
            Files.write(output, bytes);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            QueryPlanner.PhysicalMember member = new QueryPlanner.PhysicalMember(
                    "output.json", "OBJECT", "localobject://" + task + "/attempt-1/7/1/objects/output.json",
                    "sha256:" + digest, LEGACY_SCHEMA_DIGEST, digest, null, (long) bytes.length,
                    "LOCAL_FILE", "local-worker-output-v1");
            assertThatThrownBy(() -> reader.read(plan(member),
                    QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                    .as(content)
                    .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                    .hasMessage("WORKER_OUTPUT_V1_CONTENT_NOT_QUERYABLE");
        }
    }

    private static final String LEGACY_SCHEMA_DIGEST = HexFormat.of().formatHex(sha("worker-runtime-simulation-output/v1"));

    private static byte[] sha(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private QueryPlanner.PhysicalMember v2Member(String task, String content, Long rowCount) throws Exception {
        return v2Member(task, content.getBytes(StandardCharsets.UTF_8), rowCount);
    }

    private QueryPlanner.PhysicalMember v2Member(String task, byte[] bytes, Long rowCount) throws Exception {
        Path output = root.resolve(task + "/attempt-1/7/1/objects/output.json");
        Files.createDirectories(output.getParent());
        Files.write(output, bytes);
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        return new QueryPlanner.PhysicalMember(
                "output.json", "OBJECT", "localobject://" + task + "/attempt-1/7/1/objects/output.json",
                "sha256:" + digest, PocReadModel.workerOutputSchemaDigestV2(), digest, rowCount,
                (long) bytes.length, "LOCAL_FILE", "local-worker-output-v1");
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan("orders.search", "v1", "dataset", "version", "publication",
                1, "manifest-1", "a".repeat(64), "2",
                new DatasetReadContractIdentity("dataset", "orders-read", "v1", "schema-v1", "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 2, 2),
                "orders", "orders_table", List.of(member),
                List.of(new QueryPlanner.FieldBinding("field.order-id", "order_id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }
}
