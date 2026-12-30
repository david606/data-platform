package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.execution.output.DorisDwdTaobaoShangouOrderItemWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DwdTaobaoShangouOrderItemOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputRegistrationRepository;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransformer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 商品明细 Claim 批次写入：多行、Manifest rowCount、同 Claim 幂等与冲突。
 */
class DorisWorkerOutputWriterAdapterTaobaoOrderItemTest {

    private static final String TASK_ID = "task-taobao-item-1";
    private static final String ATTEMPT_ID = "attempt-taobao-item-1";
    private static final long FENCING_TOKEN = 11L;
    private static final long CLAIM_GENERATION = 2L;
    private static final String ORDER_ID = "8097180360010136914";

    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper mapper = new ObjectMapper();
    private DorisDwdTaobaoShangouOrderItemWriter dorisWriter;
    private DorisWorkerOutputWriterAdapter adapter;
    private Path manifestPath;
    private String output;
    private DwdTaobaoShangouOrderItemBatch expectedBatch;

    @BeforeEach
    void setUp() throws Exception {
        dorisWriter = mock(DorisDwdTaobaoShangouOrderItemWriter.class);
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new DwdTaobaoShangouOrderItemOutputTypeWriter(dorisWriter, mapper)));
        adapter = new DorisWorkerOutputWriterAdapter(
                mock(DorisWorkerOutputWriter.class),
                registry,
                mock(WorkerOutputRegistrationRepository.class),
                new LocalWorkerManifestWriter(temporaryDirectory.toRealPath(), mapper),
                mapper);
        manifestPath = temporaryDirectory.resolve(TASK_ID).resolve(ATTEMPT_ID)
                .resolve(Long.toString(FENCING_TOKEN)).resolve(Long.toString(CLAIM_GENERATION))
                .resolve("manifest.json");
        expectedBatch = batchFromFixture();
        output = outputJson(expectedBatch);
    }

    @Test
    void persistsBatchRowsAndManifestRowCountEqualsPhysicalRows() throws Exception {
        List<DwdTaobaoShangouOrderItemBatch> inserted = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            inserted.add(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisDwdTaobaoShangouOrderItemWriter.ReadResult.notFound())
                .thenReturn(DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(expectedBatch));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output);

        assertThat(inserted).hasSize(1);
        assertThat(inserted.getFirst().rowCount()).isEqualTo(6);
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("objectKey").asText()).isEqualTo("dwd_taobao_shangou_order_item");
        assertThat(member.path("rowCount").asLong()).isEqualTo(6);
        assertThat(member.path("contentDigest").asText()).isEqualTo(expectedBatch.contentDigest());
        assertThat(member.path("byteSize").asLong()).isEqualTo(expectedBatch.canonicalBytes().length);
    }

    @Test
    void skipsInsertWhenSameClaimAlreadyExistsWithSameContent() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(expectedBatch));
        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output);
        verify(dorisWriter, never()).write(any(DwdTaobaoShangouOrderItemBatch.class));
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("rowCount").asLong()).isEqualTo(6);
    }

    @Test
    void conflictsWhenSameClaimExistsWithDifferentContent() throws Exception {
        DwdTaobaoShangouOrderItemRow first = expectedBatch.rows().getFirst();
        DwdTaobaoShangouOrderItemRow changed = new DwdTaobaoShangouOrderItemRow(
                first.taskId(), first.attemptId(), first.fencingToken(), first.claimGeneration(),
                first.itemLineKey(), first.orderId(), first.itemSeq(), first.parentItemLineKey(),
                first.itemType(), first.itemTypeRule(), first.itemTypeEvidence(),
                first.platformItemIdRaw(), first.platformSkuIdRaw(), first.uniqueIdRaw(),
                first.rawFoodType(), first.rawGroupType(),
                first.quantity(), first.unitPrice(), "13.500000", first.userPayAmount(),
                first.ownsOrderAmount(), first.amountUnit(), first.amountSemantics(),
                first.amountEvidence(), first.joinRule(),
                first.sourceHeaderDatasetVersionId(), first.sourceHeaderTaskId(), first.sourceHeaderAttemptId(),
                first.sourceHeaderFencingToken(), first.sourceHeaderClaimGeneration(),
                first.sourceHeaderContentDigest(),
                first.sourceDetailDatasetVersionId(), first.sourceDetailTaskId(), first.sourceDetailAttemptId(),
                first.sourceDetailFencingToken(), first.sourceDetailClaimGeneration(),
                first.sourceDetailContentDigest());
        List<DwdTaobaoShangouOrderItemRow> conflictRows = new ArrayList<>(expectedBatch.rows());
        conflictRows.set(0, changed);
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(
                        new DwdTaobaoShangouOrderItemBatch(conflictRows)));
        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        verify(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        assertThat(Files.exists(manifestPath)).isFalse();
    }

    @Test
    void recoversPartialClaimWriteAndPublishesCompleteManifest() throws Exception {
        AtomicReference<DwdTaobaoShangouOrderItemBatch> stored = new AtomicReference<>(
                new DwdTaobaoShangouOrderItemBatch(expectedBatch.rows().subList(0, 2)));
        org.mockito.Mockito.doAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenAnswer(invocation -> DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(stored.get()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output);

        verify(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("rowCount").asLong()).isEqualTo(6);
        assertThat(stored.get()).isEqualTo(expectedBatch);
    }

    @Test
    void doesNotPublishManifestWhenPartialWriteCannotBeConfirmed() throws Exception {
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenReturn(DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(
                        new DwdTaobaoShangouOrderItemBatch(expectedBatch.rows().subList(0, 2))));
        org.mockito.Mockito.doThrow(new IllegalStateException("DORIS_INSERT_FAILED"))
                .when(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));

        assertThatThrownBy(() -> adapter.persistForClaim(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class);
        assertThat(Files.exists(manifestPath)).isFalse();
    }

    @Test
    void duplicateExecutionKeepsSameManifestRowCount() throws Exception {
        AtomicReference<DwdTaobaoShangouOrderItemBatch> stored = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenAnswer(invocation -> stored.get() == null
                        ? DorisDwdTaobaoShangouOrderItemWriter.ReadResult.notFound()
                        : DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(stored.get()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output);
        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output);

        verify(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        JsonNode member = mapper.readTree(Files.readAllBytes(manifestPath)).path("members").get(0);
        assertThat(member.path("rowCount").asLong()).isEqualTo(6);
    }

    @Test
    void readsFullBatchByClaimTuple() {
        AtomicReference<DwdTaobaoShangouOrderItemBatch> stored = new AtomicReference<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return null;
        }).when(dorisWriter).write(any(DwdTaobaoShangouOrderItemBatch.class));
        when(dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION))
                .thenAnswer(invocation -> stored.get() == null
                        ? DorisDwdTaobaoShangouOrderItemWriter.ReadResult.notFound()
                        : DorisDwdTaobaoShangouOrderItemWriter.ReadResult.found(stored.get()));

        adapter.persistForClaim(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION, output);
        DorisDwdTaobaoShangouOrderItemWriter.ReadResult read =
                dorisWriter.read(TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        assertThat(read.present()).isTrue();
        assertThat(read.batch().rows()).hasSize(6);
        assertThat(read.batch()).isEqualTo(expectedBatch);
    }

    private DwdTaobaoShangouOrderItemBatch batchFromFixture() throws Exception {
        List<DwdTaobaoShangouOrderItemRow> rows = TaobaoShangouOrderItemTransformer.expand(
                ORDER_ID,
                mapper.readTree(com.mtx.dataplatform.workerruntime.execution.taobao
                        .TaobaoShangouOrderItemTransformerTest.packageFixture()),
                com.mtx.dataplatform.workerruntime.execution.taobao
                        .TaobaoShangouOrderItemTransformerTest.header(),
                "vheader", "vdetail", "ods-detail-task", "ods-detail-attempt", 1L, 1L, "a".repeat(64),
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION);
        return new DwdTaobaoShangouOrderItemBatch(rows);
    }

    private String outputJson(DwdTaobaoShangouOrderItemBatch batch) throws Exception {
        var root = mapper.createObjectNode();
        root.put("output_type", DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE);
        var rows = root.putArray("rows");
        for (DwdTaobaoShangouOrderItemRow row : batch.rows()) {
            var node = rows.addObject();
            node.put("item_line_key", row.itemLineKey());
            node.put("order_id", row.orderId());
            node.put("item_seq", Integer.toString(row.itemSeq()));
            putNullable(node, "parent_item_line_key", row.parentItemLineKey());
            node.put("item_type", row.itemType());
            node.put("item_type_rule", row.itemTypeRule());
            node.put("item_type_evidence", row.itemTypeEvidence());
            putNullable(node, "platform_item_id_raw", row.platformItemIdRaw());
            putNullable(node, "platform_sku_id_raw", row.platformSkuIdRaw());
            putNullable(node, "unique_id_raw", row.uniqueIdRaw());
            putNullable(node, "raw_food_type", row.rawFoodType());
            putNullable(node, "raw_group_type", row.rawGroupType());
            putNullable(node, "quantity", row.quantity());
            putNullable(node, "unit_price", row.unitPrice());
            putNullable(node, "line_amount", row.lineAmount());
            putNullable(node, "user_pay_amount", row.userPayAmount());
            node.put("owns_order_amount", Boolean.toString(row.ownsOrderAmount()));
            node.put("amount_unit", row.amountUnit());
            node.put("amount_semantics", row.amountSemantics());
            node.put("amount_evidence", row.amountEvidence());
            node.put("join_rule", row.joinRule());
            node.put("source_header_dataset_version_id", row.sourceHeaderDatasetVersionId());
            node.put("source_header_task_id", row.sourceHeaderTaskId());
            node.put("source_header_attempt_id", row.sourceHeaderAttemptId());
            node.put("source_header_fencing_token", row.sourceHeaderFencingToken());
            node.put("source_header_claim_generation", row.sourceHeaderClaimGeneration());
            node.put("source_header_content_digest", row.sourceHeaderContentDigest());
            node.put("source_detail_dataset_version_id", row.sourceDetailDatasetVersionId());
            node.put("source_detail_task_id", row.sourceDetailTaskId());
            node.put("source_detail_attempt_id", row.sourceDetailAttemptId());
            node.put("source_detail_fencing_token", row.sourceDetailFencingToken());
            node.put("source_detail_claim_generation", row.sourceDetailClaimGeneration());
            node.put("source_detail_content_digest", row.sourceDetailContentDigest());
        }
        return mapper.writeValueAsString(root);
    }

    private static void putNullable(com.fasterxml.jackson.databind.node.ObjectNode node, String field, String value) {
        if (value == null) {
            node.putNull(field);
        } else {
            node.put(field, value);
        }
    }
}
