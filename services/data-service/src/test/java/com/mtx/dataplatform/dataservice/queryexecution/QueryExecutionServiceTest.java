package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyReadModel;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReadResult;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReader;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QueryExecutionServiceTest {

    private static final String CONTRACT_DIGEST = "a".repeat(64);
    private static final String SCHEMA_DIGEST = "b".repeat(64);

    @Test
    void shouldExecuteExactDefinitionAgainstResolvedPublishedSnapshot() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        QueryDefinition definition = definition(context.contractIdentity());
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class))).thenReturn(definition);

        AtomicReference<QueryPlanner.LogicalQueryPlan> receivedPlan = new AtomicReference<>();
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            receivedPlan.set(plan);
            return new PhysicalReadResult(List.of(
                    Map.of("field.order-id", "A-100"),
                    Map.of("field.order-id", "A-101"),
                    Map.of("field.order-id", "A-102")), 3);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        QueryExecutionService.QueryExecutionResult result = service.execute(
                "orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20));

        assertThat(receivedPlan.get()).isNotNull();
        assertThat(receivedPlan.get().datasetVersionId()).isEqualTo("dataset-version-7");
        assertThat(receivedPlan.get().members()).extracting(QueryPlanner.PhysicalMember::physicalLocator)
                .containsExactly("doris://poc/orders-part-1");
        assertThat(result.queryId()).isEqualTo("orders.search");
        assertThat(result.queryVersion()).isEqualTo("v1");
        assertThat(result.datasetVersionId()).isEqualTo("dataset-version-7");
        assertThat(result.pointerRevision()).isEqualTo(7L);
        assertThat(result.rows()).containsExactly(
                Map.of("field.order-id", "A-100"),
                Map.of("field.order-id", "A-101"),
                Map.of("field.order-id", "A-102"));
        assertThat(result.totalRows()).isEqualTo(3L);

        var order = inOrder(publicationResolver, definitionResolver);
        order.verify(publicationResolver).resolveContext(eq("orders"), any(QueryExecutionDeadline.class));
        order.verify(definitionResolver).resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class));
    }

    @Test
    void shouldRejectQueryDefinitionBoundToAnotherPublishedContract() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        DatasetReadContractIdentity otherIdentity = new DatasetReadContractIdentity(
                "orders", "orders-read", "v1", "schema-v1", "c".repeat(64));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(otherIdentity));
        PhysicalReader reader = mock(PhysicalReader.class);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryDefinitionBindingException.class)
                .hasMessageContaining("exact published read contract");
        verify(reader, never()).read(any(), any(), any());
    }

    @Test
    void shouldRejectStaleDwsQueryV1WhenPublishedPointerPinsContractV2() {
        DatasetReadContract published = DwsMeituanOrderStatusDailyReadModel.datasetReadContract();
        QueryDefinition currentQuery = DwsMeituanOrderStatusDailyReadModel.queryDefinition();
        DatasetReadContractIdentity publishedIdentity = published.identity();
        DatasetReadContractIdentity staleV1 = new DatasetReadContractIdentity(
                publishedIdentity.datasetId(),
                publishedIdentity.contractId(),
                "v1",
                publishedIdentity.schemaVersion(),
                "761b2f5bc3666f883687bad8c27b48e0fd7408fe44be9aba86b5689197b658d3");
        QueryDefinition staleQuery = new QueryDefinition(
                currentQuery.queryId(),
                "v1",
                staleV1,
                currentQuery.logicalObjectId(),
                currentQuery.outputFieldIds(),
                currentQuery.parameters(),
                currentQuery.filterTemplates(),
                currentQuery.sortTemplates(),
                currentQuery.pagePolicy(),
                currentQuery.executionLimits());

        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = dwsPublishedContext(published);
        when(publicationResolver.resolveContext(eq(publishedIdentity.datasetId()), any(QueryExecutionDeadline.class)))
                .thenReturn(context);
        when(definitionResolver.resolveExact(
                eq(publishedIdentity.datasetId()),
                eq(currentQuery.queryId()),
                eq("v1"),
                any(QueryExecutionDeadline.class))).thenReturn(staleQuery);
        PhysicalReader reader = mock(PhysicalReader.class);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThat(currentQuery.queryVersion()).isEqualTo("v2");
        assertThat(publishedIdentity.contractVersion()).isEqualTo("v2");
        assertThatThrownBy(() -> service.execute(
                publishedIdentity.datasetId(),
                currentQuery.queryId(),
                "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 10)))
                .isInstanceOf(QueryExecutionService.QueryDefinitionBindingException.class)
                .hasMessageContaining("exact published read contract");
        verify(reader, never()).read(any(), any(), any());
    }

    @Test
    void shouldNotInvokeReaderWhenRequestValidationFails() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        QueryDefinition definition = definition(context.contractIdentity());
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class))).thenReturn(definition);
        PhysicalReader reader = mock(PhysicalReader.class);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of("unexpected", "x"), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryRequestValidator.QueryRequestValidationException.class)
                .hasMessageContaining("Unknown query parameter");
        verify(reader, never()).read(any(), any(), any());
    }

    @Test
    void shouldFailClosedWhenNoPhysicalReaderIsConfigured() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        QueryExecutionService service = new QueryExecutionService(publicationResolver, definitionResolver, () -> null);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.PhysicalReaderUnavailableException.class);
    }

    @Test
    void shouldRejectReaderRowsOutsideGovernedProjection() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> new PhysicalReadResult(
                List.of(Map.of("field.order-id", "A-100", "physical_secret", "must-not-escape")), 1);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 2)))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining("projection");
    }

    @Test
    void shouldRejectReaderReturningMoreRowsThanRequestedPage() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> new PhysicalReadResult(
                List.of(Map.of("field.order-id", "A"), Map.of("field.order-id", "B")), 2);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 1)))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining("incomplete page");
    }


    @Test
    void shouldRejectReaderReturningAnIncompletePage() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> new PhysicalReadResult(
                List.of(Map.of("field.order-id", "A")), 3);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 2)))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining("incomplete page")
                .hasMessageContaining("expected 2 rows but received 1");
    }

    @Test
    void shouldRejectNonEmptyRowsForAnOutOfRangePage() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> new PhysicalReadResult(
                List.of(Map.of("field.order-id", "unexpected")), 1);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, () -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 2, 1)))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining("incomplete page")
                .hasMessageContaining("expected 0 rows but received 1");
    }

    @Test
    void shouldApplyDefinitionTimeoutFromExecuteEntryAndSkipReaderWhenAlreadyExpired() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class)))
                .thenAnswer(invocation -> {
            clock.set(3_100_000_000L);
            return context;
        });
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = mock(PhysicalReader.class);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader,
                new QueryExecutionTimeoutProperties(), clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        verify(definitionResolver).resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class));
        verify(reader, never()).read(any(), any(), any());
    }

    @Test
    void shouldStopBeforeDefinitionResolutionWhenPublicationConsumesServiceBudget() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();
        properties.setMaxRequestDuration(java.time.Duration.ofSeconds(1));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class)))
                .thenAnswer(invocation -> {
            clock.set(1_000_000_000L);
            return context();
        });
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> mock(PhysicalReader.class),
                properties, clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        verify(definitionResolver, never()).resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class));
    }

    /** 发布解析拿到的是入口预算；此时 Definition 的 3000 毫秒时限尚未收紧这份预算。 */
    @Test
    void shouldPassEntryDeadlineToPublicationBeforeApplyingDefinitionTimeout() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();
        properties.setMaxRequestDuration(Duration.ofSeconds(5));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class)))
                .thenAnswer(invocation -> {
                    QueryExecutionDeadline passed = invocation.getArgument(1);
                    assertThat(passed.remainingNanos()).isEqualTo(Duration.ofSeconds(5).toNanos());
                    return context;
                });
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader, properties, clock::get);

        service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20));
    }

    /** Definition 时限不短于服务上限时，Reader 拿到的就是入口那一份 Deadline。 */
    @Test
    void shouldPassTheSameDeadlineInstanceToTheReaderWhenDefinitionDoesNotTightenIt() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        AtomicReference<QueryExecutionDeadline> publicationDeadline = new AtomicReference<>();
        AtomicReference<QueryExecutionDeadline> readerDeadline = new AtomicReference<>();
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();
        properties.setMaxRequestDuration(Duration.ofSeconds(5));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class)))
                .thenAnswer(invocation -> {
                    publicationDeadline.set(invocation.getArgument(1));
                    return context;
                });
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity(), 10_000));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            readerDeadline.set(deadline);
            return new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader, properties, clock::get);

        service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20));

        assertThat(readerDeadline.get()).isSameAs(publicationDeadline.get());
        assertThat(readerDeadline.get().remainingNanos()).isEqualTo(Duration.ofSeconds(5).toNanos());
    }

    /** 收紧后的剩余预算从入口时刻计算；发布阶段已经消耗的时间不会再发一份完整 Definition 时限。 */
    @Test
    void shouldPassTightenedDefinitionBudgetToTheReader() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        AtomicReference<QueryExecutionDeadline> publicationDeadline = new AtomicReference<>();
        AtomicReference<QueryExecutionDeadline> readerDeadline = new AtomicReference<>();
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();
        properties.setMaxRequestDuration(Duration.ofSeconds(5));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class)))
                .thenAnswer(invocation -> {
                    publicationDeadline.set(invocation.getArgument(1));
                    clock.addAndGet(Duration.ofSeconds(1).toNanos());
                    return context;
                });
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity(), 3000));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            readerDeadline.set(deadline);
            return new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader, properties, clock::get);

        service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20));

        assertThat(readerDeadline.get()).isNotSameAs(publicationDeadline.get());
        assertThat(publicationDeadline.get().remainingNanos()).isEqualTo(Duration.ofSeconds(4).toNanos());
        assertThat(readerDeadline.get().remainingNanos()).isEqualTo(Duration.ofSeconds(2).toNanos());
        clock.addAndGet(Duration.ofMillis(200).toNanos());
        assertThat(publicationDeadline.get().remainingNanos()).isEqualTo(Duration.ofMillis(3800).toNanos());
        assertThat(readerDeadline.get().remainingNanos()).isEqualTo(Duration.ofMillis(1800).toNanos());
    }

    /** Reader 执行期间预算耗尽时，服务不得把已经读出的行返回给调用方。 */
    @Test
    void shouldRejectLateReaderResultWhenBudgetExpiresDuringRead() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        AtomicBoolean readStarted = new AtomicBoolean();
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();
        properties.setMaxRequestDuration(Duration.ofSeconds(5));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity(), 3000));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            assertThat(deadline.isExpired()).isFalse();
            readStarted.set(true);
            clock.addAndGet(Duration.ofMillis(3000).toNanos());
            return new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader, properties, clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        assertThat(readStarted).isTrue();
    }

    @Test
    void shouldRejectReaderTotalRowsAboveDefinitionExecutionLimit() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity(), 3000, 2));
        PhysicalReader reader = (plan, deadline, cancellationContext) ->
                new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 3);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 2)))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining("total row count above the query execution limit");
    }

    @Test
    void shouldStopAfterReaderReportsCancellationBeforeReturningItsResult() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicReference<QueryCancellationContext> receivedCancellation = new AtomicReference<>();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            receivedCancellation.set(cancellationContext);
            cancellationContext.cancel(QueryCancellationReason.CLIENT_DISCONNECTED);
            return new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionCancelledException.class)
                .satisfies(exception -> assertThat(
                        ((QueryExecutionService.QueryExecutionCancelledException) exception).reason())
                        .isEqualTo(QueryCancellationReason.CLIENT_DISCONNECTED));
        assertThat(receivedCancellation.get().reason()).isEqualTo(QueryCancellationReason.CLIENT_DISCONNECTED);
    }

    @Test
    void shouldPreserveEarlierCancellationWhenDeadlineExpiresBeforeReaderReturns() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        AtomicReference<QueryCancellationContext> receivedCancellation = new AtomicReference<>();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            receivedCancellation.set(cancellationContext);
            cancellationContext.cancel(QueryCancellationReason.CLIENT_DISCONNECTED);
            clock.addAndGet(Duration.ofMillis(4000).toNanos());
            return new PhysicalReadResult(List.of(Map.of("field.order-id", "A-100")), 1);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader,
                new QueryExecutionTimeoutProperties(), clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionCancelledException.class)
                .satisfies(exception -> assertThat(
                        ((QueryExecutionService.QueryExecutionCancelledException) exception).reason())
                        .isEqualTo(QueryCancellationReason.CLIENT_DISCONNECTED));
        assertThat(receivedCancellation.get().reason()).isEqualTo(QueryCancellationReason.CLIENT_DISCONNECTED);
    }

    @Test
    void shouldNotClassifyOrdinaryReaderFailureAsTimeout() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            throw new IllegalStateException("storage down");
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader,
                new QueryExecutionTimeoutProperties(), clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("storage down");
    }

    @Test
    void shouldPreserveCauseWhenReaderReportsTimeout() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        IOException driverTimeout = new IOException("statement timeout");
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"), any(QueryExecutionDeadline.class)))
                .thenReturn(definition(context.contractIdentity()));
        PhysicalReader reader = (plan, deadline, cancellationContext) -> {
            throw new QueryExecutionService.QueryExecutionTimeoutException(driverTimeout);
        };
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> reader,
                new QueryExecutionTimeoutProperties(), clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class)
                .cause().isSameAs(driverTimeout);
    }

    @Test
    void shouldConvertDefinitionJdbcTimeoutIntoQueryExecutionTimeout() {
        PublishedDatasetReadResolutionService publicationResolver = mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);
        ResolvedDatasetReadContext context = context();
        AtomicLong clock = new AtomicLong();
        RuntimeException jdbcTimeout = new com.mtx.dataplatform.dataservice.queryregistry
                .QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException(
                        new java.sql.SQLTimeoutException("query timeout"));
        when(publicationResolver.resolveContext(eq("orders"), any(QueryExecutionDeadline.class))).thenReturn(context);
        when(definitionResolver.resolveExact(eq("orders"), eq("orders.search"), eq("v1"),
                any(QueryExecutionDeadline.class))).thenThrow(jdbcTimeout);
        QueryExecutionService service = new QueryExecutionService(
                publicationResolver, definitionResolver, plan -> mock(PhysicalReader.class),
                new QueryExecutionTimeoutProperties(), clock::get);

        assertThatThrownBy(() -> service.execute("orders", "orders.search", "v1",
                new QueryRequestValidator.QueryRequest(Map.of(), List.of(), List.of(), 1, 20)))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class)
                .cause().isSameAs(jdbcTimeout);
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity) {
        return definition(identity, 3000);
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity, int timeoutMillis) {
        return definition(identity, timeoutMillis, 100);
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity, int timeoutMillis, int maxResultRows) {
        return new QueryDefinition("orders.search", "v1", identity, "orders",
                List.of("field.order-id"), List.of(), List.of(), List.of(),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(maxResultRows, timeoutMillis, 0, 0));
    }

    private static ResolvedDatasetReadContext dwsPublishedContext(DatasetReadContract contract) {
        DatasetReadContractIdentity identity = contract.identity();
        var mapping = contract.logicalObjects().getFirst().physicalMapping();
        PublishedDatasetSnapshot.Member member = new PublishedDatasetSnapshot.Member(
                mapping.physicalObjectName(),
                contract.logicalObjects().getFirst().logicalObjectId(),
                "OBJECT",
                "doris://data_platform_poc/dws_meituan_order_status_daily/task/attempt/1/1",
                "sha256:" + "e".repeat(64),
                mapping.schemaDigest(),
                "e".repeat(64),
                1L,
                277L,
                "DORIS",
                DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID);
        PublishedDatasetSnapshot snapshot = new PublishedDatasetSnapshot(
                identity.datasetId(),
                "version-7972fac034a82d41c38425cb560cbc92",
                "intent-7972fac034a82d41c38425cb560cbc92",
                "publication-7972fac034a82d41c38425cb560cbc92",
                "PUBLISH",
                2L,
                "manifest-dws",
                "f".repeat(64),
                "2",
                1L,
                identity.schemaVersion(),
                identity.contractId(),
                identity.contractVersion(),
                identity.contractDigest(),
                1,
                LocalDateTime.parse("2026-12-29T08:45:00"),
                List.of(member));
        return new ResolvedDatasetReadContext(snapshot, contract, identity);
    }

    private static ResolvedDatasetReadContext context() {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                "orders", "orders-read", "v1", "schema-v1", CONTRACT_DIGEST);
        List<FieldDefinition> fields = List.of(new FieldDefinition(
                "field.order-id", "orderId", FieldDefinition.LogicalType.STRING, false, null, null));
        LogicalObjectDefinition logicalObject = new LogicalObjectDefinition("orders", fields,
                new PhysicalMapping("ods_order", SCHEMA_DIGEST,
                        Map.of("field.order-id", "order_id")));
        QueryCapability capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false, Set.of())));
        DatasetReadContract contract = new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                "JCS-SHA256/1", List.of(logicalObject), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion"));
        PublishedDatasetSnapshot.Member member = new PublishedDatasetSnapshot.Member(
                "part-1", "orders", "TABLE", "doris://poc/orders-part-1",
                "object-v1", SCHEMA_DIGEST, null, 10L, 1024L);
        PublishedDatasetSnapshot snapshot = new PublishedDatasetSnapshot(
                "orders", "dataset-version-7", "v7", "publication-7", "PUBLISH",
                7L, "manifest-7", CONTRACT_DIGEST, "1", 1L, "schema-v1",
                "orders-read", "v1", CONTRACT_DIGEST, 1,
                LocalDateTime.parse("2026-12-12T08:00:00"), List.of(member));
        return new ResolvedDatasetReadContext(snapshot, contract, identity);
    }
}
