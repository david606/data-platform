package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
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
