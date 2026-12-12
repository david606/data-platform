package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReadResult;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReader;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReaderRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Coordinates one governed query execution without exposing storage details to the caller.
 *
 * <p>The service fixes the published read context first, resolves the exact Query Definition,
 * validates caller values, builds a logical plan, and only then delegates to an available
 * PhysicalReader. No reader is selected implicitly: deployments without a configured adapter
 * fail closed. The current synchronous reader SPI does not yet enforce the definition timeout
 * or provide cancellation; that contract must be added before a production storage adapter.</p>
 */
@Service
public final class QueryExecutionService {

    private final PublishedDatasetReadResolutionService publishedDatasetResolver;
    private final QueryDefinitionResolver queryDefinitionResolver;
    private final QueryRequestValidator requestValidator = new QueryRequestValidator();
    private final QueryPlanner planner = new QueryPlanner();
    private final Function<QueryPlanner.LogicalQueryPlan, PhysicalReader> physicalReaderResolver;
    private final QueryExecutionTimeoutProperties timeoutProperties;
    private final LongSupplier nanoTime;

    /**
     * 保留集成测试及显式构造场景使用的兼容入口；生产 Spring Bean 使用带配置参数的构造器。
     */
    public QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            PhysicalReaderRegistry physicalReaderRegistry
    ) {
        this(publishedDatasetResolver, queryDefinitionResolver, physicalReaderRegistry,
                new QueryExecutionTimeoutProperties());
    }

    @Autowired
    public QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            PhysicalReaderRegistry physicalReaderRegistry,
            QueryExecutionTimeoutProperties timeoutProperties
    ) {
        this(publishedDatasetResolver, queryDefinitionResolver,
                Objects.requireNonNull(physicalReaderRegistry, "physicalReaderRegistry")::resolve,
                timeoutProperties, System::nanoTime);
    }

    QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            Supplier<PhysicalReader> physicalReaderSupplier
    ) {
        this(publishedDatasetResolver, queryDefinitionResolver, plan -> physicalReaderSupplier.get(),
                new QueryExecutionTimeoutProperties(), System::nanoTime);
    }

    QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            Function<QueryPlanner.LogicalQueryPlan, PhysicalReader> physicalReaderResolver
    ) {
        this(publishedDatasetResolver, queryDefinitionResolver, physicalReaderResolver,
                new QueryExecutionTimeoutProperties(), System::nanoTime);
    }

    QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            Function<QueryPlanner.LogicalQueryPlan, PhysicalReader> physicalReaderResolver,
            QueryExecutionTimeoutProperties timeoutProperties,
            LongSupplier nanoTime
    ) {
        this.publishedDatasetResolver = Objects.requireNonNull(publishedDatasetResolver, "publishedDatasetResolver");
        this.queryDefinitionResolver = Objects.requireNonNull(queryDefinitionResolver, "queryDefinitionResolver");
        this.physicalReaderResolver = Objects.requireNonNull(physicalReaderResolver, "physicalReaderResolver");
        this.timeoutProperties = Objects.requireNonNull(timeoutProperties, "timeoutProperties");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    /**
     * Executes an exact query version against the currently published dataset snapshot.
     * The request contains only governed parameter and template selections, never SQL or physical IDs.
     */
    public QueryExecutionResult execute(
            String datasetId,
            String queryId,
            String queryVersion,
            QueryRequestValidator.QueryRequest request
    ) {
        // 在入口立即启动预算，确保前置解析耗时也计入 Definition 的执行时限。
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(
                timeoutProperties.getMaxRequestDuration(), nanoTime);
        requireText(datasetId, "datasetId");
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        Objects.requireNonNull(request, "request");

        // 先固定已发布快照，再按完整 Contract Identity 解析 Contract；两次 HTTP 共用入口 Deadline。
        ResolvedDatasetReadContext readContext = publishedDatasetResolver.resolveContext(datasetId, deadline);
        ensureWithinDeadline(deadline);
        if (!datasetId.equals(readContext.snapshot().datasetId())) {
            throw new IllegalStateException("resolved published snapshot belongs to another dataset");
        }

        ensureWithinDeadline(deadline);
        QueryDefinition definition = queryDefinitionResolver.resolveExact(datasetId, queryId, queryVersion);
        // Definition 的 timeout 从 execute 入口起算，而不是从 Definition 解析完成后重新计时。
        deadline = deadline.withMaximumDuration(Duration.ofMillis(definition.executionLimits().timeoutMillis()));
        ensureWithinDeadline(deadline);
        if (!queryId.equals(definition.queryId())
                || !queryVersion.equals(definition.queryVersion())
                || !datasetId.equals(definition.contractIdentity().datasetId())) {
            throw new IllegalStateException("resolved Query Definition does not match the requested exact identity");
        }
        if (!readContext.contractIdentity().equals(definition.contractIdentity())) {
            throw new QueryDefinitionBindingException("Query Definition is not bound to the exact published read contract");
        }

        QueryRequestValidator.ValidatedQueryRequest validated = requestValidator.validate(definition, request);
        ensureWithinDeadline(deadline);
        QueryPlanner.LogicalQueryPlan plan = planner.plan(readContext, definition, validated);
        ensureWithinDeadline(deadline);

        PhysicalReader reader = physicalReaderResolver.apply(plan);
        ensureWithinDeadline(deadline);
        if (reader == null) {
            throw new PhysicalReaderUnavailableException();
        }
        PhysicalReadResult readResult = Objects.requireNonNull(reader.read(plan), "physical reader result");
        // 同步 Reader 目前不能保证底层调用被中断；此检查只阻止迟到结果返回给调用方。
        ensureWithinDeadline(deadline);
        validateReaderResult(definition, validated, readResult);

        return new QueryExecutionResult(
                plan.queryId(), plan.queryVersion(), plan.datasetId(), plan.datasetVersionId(),
                plan.publicationId(), plan.pointerRevision(), plan.pageNumber(), plan.pageSize(),
                readResult.rows(), readResult.totalRows());
    }

    private static void ensureWithinDeadline(QueryExecutionDeadline deadline) {
        if (deadline.isExpired()) {
            throw new QueryExecutionTimeoutException();
        }
    }

    private static void validateReaderResult(
            QueryDefinition definition,
            QueryRequestValidator.ValidatedQueryRequest request,
            PhysicalReadResult result
    ) {
        if (result.rows().size() > request.pageSize()) {
            throw new ReaderContractViolationException("PhysicalReader returned more rows than the requested page size");
        }
        Set<String> expectedFields = new LinkedHashSet<>(definition.outputFieldIds());
        for (Map<String, Object> row : result.rows()) {
            if (!row.keySet().equals(expectedFields)) {
                throw new ReaderContractViolationException(
                        "PhysicalReader row fields do not exactly match the Query Definition projection");
            }
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    public record QueryExecutionResult(
            String queryId,
            String queryVersion,
            String datasetId,
            String datasetVersionId,
            String publicationId,
            long pointerRevision,
            int pageNumber,
            int pageSize,
            List<Map<String, Object>> rows,
            long totalRows
    ) {
        public QueryExecutionResult {
            requireText(queryId, "queryId");
            requireText(queryVersion, "queryVersion");
            requireText(datasetId, "datasetId");
            requireText(datasetVersionId, "datasetVersionId");
            requireText(publicationId, "publicationId");
            if (pointerRevision < 1 || pageNumber < 1 || pageSize < 1 || totalRows < 0) {
                throw new IllegalArgumentException("query execution result has invalid snapshot or paging metadata");
            }
            Objects.requireNonNull(rows, "rows");
            if (rows.size() > pageSize || rows.size() > totalRows) {
                throw new IllegalArgumentException("query execution result row counts are inconsistent");
            }
            rows = rows.stream()
                    .map(row -> Collections.unmodifiableMap(new LinkedHashMap<>(row)))
                    .toList();
        }
    }

    /**
     * Signals that a registered query version is valid in isolation but bound to a different
     * immutable read contract than the dataset snapshot selected for this execution.
     */
    public static class QueryDefinitionBindingException extends IllegalStateException {
        public QueryDefinitionBindingException(String message) {
            super(message);
        }
    }

    public static class PhysicalReaderUnavailableException extends IllegalStateException {
        public PhysicalReaderUnavailableException() {
            super("No PhysicalReader adapter is configured for Data Service");
        }
    }

    /**
     * 查询执行预算已经耗尽。
     *
     * <p>无原因构造表示预算检查发现剩余时间为零，对应请求尚未发起。
     * 携带原因时，原因应是本次剩余预算触发的 HTTP 超时。
     * 该异常不表示底层 HTTP、JDBC 或存储请求已被证实取消。</p>
     */
    public static class QueryExecutionTimeoutException extends RuntimeException {
        public QueryExecutionTimeoutException() {
            super("Query execution exceeded its effective time budget");
        }

        public QueryExecutionTimeoutException(Throwable cause) {
            super("Query execution exceeded its effective time budget", cause);
        }
    }

    public static class ReaderContractViolationException extends IllegalStateException {
        public ReaderContractViolationException(String message) {
            super(message);
        }
    }
}
