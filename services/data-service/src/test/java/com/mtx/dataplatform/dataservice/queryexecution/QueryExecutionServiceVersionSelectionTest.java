package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReadResult;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReader;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 查询执行入口的显式 Dataset Version 选择测试。
 *
 * <p>验证：未指定版本时仍走 Pointer 解析入口；指定版本时只解析该版本；
 * 查询结果明确回显实际使用的 datasetVersionId；版本不属于请求数据集时拒绝执行。</p>
 */
class QueryExecutionServiceVersionSelectionTest {

    private static final String CONTRACT_DIGEST = "a".repeat(64);
    private static final String SCHEMA_DIGEST = "b".repeat(64);

    @Test
    void shouldResolveCurrentPublishedVersionWhenNoVersionIsRequested() {
        var context = context("dataset-version-7", "publication-7", 7L);
        var resolver = mock(PublishedDatasetReadResolutionService.class);
        var definitions = mock(QueryDefinitionResolver.class);
        when(resolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitions.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        var service = new QueryExecutionService(resolver, definitions, () -> oneRowReader());

        var result = service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20));

        assertThat(result.datasetVersionId()).isEqualTo("dataset-version-7");
        assertThat(result.pointerRevision()).isEqualTo(7L);
        verify(resolver, never()).resolveContext(any(String.class), any(String.class), any(QueryExecutionDeadline.class));
    }

    @Test
    void shouldResolveExplicitHistoricalVersionAndReportItInTheResult() {
        var context = context("dataset-version-3", "publication-3", 3L);
        var resolver = mock(PublishedDatasetReadResolutionService.class);
        var definitions = mock(QueryDefinitionResolver.class);
        when(resolver.resolveContext(eq("orders"), eq("dataset-version-3"), any(QueryExecutionDeadline.class)))
                .thenReturn(context);
        when(definitions.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        var service = new QueryExecutionService(resolver, definitions, () -> oneRowReader());

        var result = service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20, "dataset-version-3"));

        assertThat(result.datasetVersionId()).isEqualTo("dataset-version-3");
        assertThat(result.publicationId()).isEqualTo("publication-3");
        assertThat(result.pointerRevision()).isEqualTo(3L);
        verify(resolver).resolveContext(eq("orders"), eq("dataset-version-3"), any(QueryExecutionDeadline.class));
        verify(resolver, never()).resolveContext(any(String.class), any(QueryExecutionDeadline.class));
    }

    @Test
    void shouldPlanAgainstTheExplicitVersionSnapshot() {
        var context = context("dataset-version-3", "publication-3", 3L);
        var resolver = mock(PublishedDatasetReadResolutionService.class);
        var definitions = mock(QueryDefinitionResolver.class);
        when(resolver.resolveContext(eq("orders"), eq("dataset-version-3"), any(QueryExecutionDeadline.class)))
                .thenReturn(context);
        when(definitions.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        AtomicReference<QueryPlanner.LogicalQueryPlan> receivedPlan = new AtomicReference<>();
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            receivedPlan.set(plan);
            return new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        };
        var service = new QueryExecutionService(resolver, definitions, () -> reader);

        service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20, "dataset-version-3"));

        assertThat(receivedPlan.get()).isNotNull();
        assertThat(receivedPlan.get().datasetVersionId()).isEqualTo("dataset-version-3");
        assertThat(receivedPlan.get().publicationId()).isEqualTo("publication-3");
        assertThat(receivedPlan.get().pointerRevision()).isEqualTo(3L);
        assertThat(receivedPlan.get().members()).extracting(QueryPlanner.PhysicalMember::physicalLocator)
                .containsExactly("doris://poc/orders-part-1");
    }

    @Test
    void shouldRejectExplicitVersionThatIsNotQueryableWithoutTouchingTheReader() {
        var resolver = mock(PublishedDatasetReadResolutionService.class);
        var definitions = mock(QueryDefinitionResolver.class);
        when(resolver.resolveContext(eq("orders"), eq("dataset-version-missing"), any(QueryExecutionDeadline.class)))
                .thenThrow(new PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException(
                        "orders", "dataset-version-missing",
                        PublishedDatasetReadResolutionService.DatasetVersionRejectionReason.NOT_FOUND));
        PhysicalReader reader = mock(PhysicalReader.class);
        var service = new QueryExecutionService(resolver, definitions, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(
                        Map.of(), List.of(), List.of(), 1, 20, "dataset-version-missing")))
                .isInstanceOf(PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException.class);
        verify(definitions, never()).resolveExact(any(), any(), any(), any());
        verify(reader, never()).read(any(), any(), any());
    }

    // ---------------------------------------------------------------- fixtures

    private static PhysicalReader oneRowReader() {
        return (plan, deadline, cancellationContext) ->
                new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity) {
        return new QueryDefinition("orders.search", "v1", identity, "orders",
                List.of("field.order-id"), List.of(), List.of(), List.of(),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0));
    }

    private static ResolvedDatasetReadContext context(
            String datasetVersionId, String publicationId, long pointerRevision
    ) {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                "orders", "orders-read", "v1", "schema-v1", CONTRACT_DIGEST);
        List<FieldDefinition> fields = List.of(new FieldDefinition(
                "field.order-id", "orderId", FieldDefinition.LogicalType.STRING, false, null, null));
        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition("orders", fields,
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        QueryCapability capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false, Set.of())));
        DatasetReadContract contract = new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                "JCS-SHA256/1", List.of(logicalObject), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion"));
        PublishedDatasetSnapshot.Member member = new PublishedDatasetSnapshot.Member(
                "part-1", "orders", "TABLE", "doris://poc/orders-part-1",
                "object-v1", SCHEMA_DIGEST, null, 10L, 1024L);
        PublishedDatasetSnapshot snapshot = new PublishedDatasetSnapshot(
                "orders", datasetVersionId, "v-" + datasetVersionId, publicationId, "PUBLISH",
                pointerRevision, "manifest-7", CONTRACT_DIGEST, "1", 1L, "schema-v1",
                "orders-read", "v1", CONTRACT_DIGEST, 1,
                LocalDateTime.parse("2026-12-12T08:00:00"), List.of(member));
        return new ResolvedDatasetReadContext(snapshot, contract, identity);
    }
}
