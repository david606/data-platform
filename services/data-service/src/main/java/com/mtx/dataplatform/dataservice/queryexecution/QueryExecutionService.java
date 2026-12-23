package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReadResult;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReader;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionRegistryRepository;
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
 * 协调一次受治理的查询执行，不向调用方暴露存储细节。
 *
 * <p>服务先固定已发布读取上下文，再解析精确的 Query Definition，校验调用方取值，
 * 生成逻辑计划，然后才交给已配置的 PhysicalReader。没有适配器时直接失败，不会隐式选择 Reader。
 * Reader 收到的是收紧后的 Deadline，并须在访问存储前检查剩余预算。
 * 这不表示 JDBC 超时已配置，也不表示查询取消或服务端停止执行已经证实。</p>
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
        QueryCancellationContext cancellationContext = new QueryCancellationContext();
        requireText(datasetId, "datasetId");
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        Objects.requireNonNull(request, "request");

        // 先固定已发布快照，再按完整 Contract Identity 解析 Contract；两次 HTTP 共用入口 Deadline。
        // 未指定 datasetVersionId 时沿用既有 Pointer 当前版本解析入口；指定时只解析该历史已发布版本。
        ResolvedDatasetReadContext readContext = request.datasetVersionId() == null
                ? publishedDatasetResolver.resolveContext(datasetId, deadline)
                : publishedDatasetResolver.resolveContext(datasetId, request.datasetVersionId(), deadline);
        ensureExecutionActive(deadline, cancellationContext);
        if (!datasetId.equals(readContext.snapshot().datasetId())) {
            throw new IllegalStateException("resolved published snapshot belongs to another dataset");
        }
        // 显式版本请求必须落在被请求的版本上，防止控制面返回其他版本时静默串版。
        if (request.datasetVersionId() != null
                && !request.datasetVersionId().equals(readContext.snapshot().datasetVersionId())) {
            throw new IllegalStateException("resolved published snapshot does not match the requested Dataset Version");
        }

        ensureExecutionActive(deadline, cancellationContext);
        QueryDefinition definition;
        try {
            definition = queryDefinitionResolver.resolveExact(datasetId, queryId, queryVersion, deadline);
        } catch (QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException exception) {
            cancellationContext.cancel(QueryCancellationReason.EXECUTION_TIMEOUT);
            throw new QueryExecutionTimeoutException(exception);
        }
        // Definition 的 timeout 从 execute 入口起算，而不是从 Definition 解析完成后重新计时。
        deadline = deadline.withMaximumDuration(Duration.ofMillis(definition.executionLimits().timeoutMillis()));
        ensureExecutionActive(deadline, cancellationContext);
        if (!queryId.equals(definition.queryId())
                || !queryVersion.equals(definition.queryVersion())
                || !datasetId.equals(definition.contractIdentity().datasetId())) {
            throw new IllegalStateException("resolved Query Definition does not match the requested exact identity");
        }
        if (!readContext.contractIdentity().equals(definition.contractIdentity())) {
            throw new QueryDefinitionBindingException("Query Definition is not bound to the exact published read contract");
        }

        QueryRequestValidator.ValidatedQueryRequest validated = requestValidator.validate(definition, request);
        ensureExecutionActive(deadline, cancellationContext);
        QueryPlanner.LogicalQueryPlan plan = planner.plan(readContext, definition, validated);
        ensureExecutionActive(deadline, cancellationContext);

        PhysicalReader reader = physicalReaderResolver.apply(plan);
        ensureExecutionActive(deadline, cancellationContext);
        if (reader == null) {
            throw new PhysicalReaderUnavailableException();
        }
        // 传入 Definition 收紧后的同一份 Deadline，此处不再 start 新预算。
        // Reader 必须在访问存储前自行检查；返回后这里再检查，只拒绝迟到结果，不能证明底层查询已取消。
        PhysicalReadResult readResult;
        try {
            readResult = Objects.requireNonNull(
                    reader.read(plan, deadline, cancellationContext), "physical reader result");
        } catch (QueryExecutionTimeoutException exception) {
            cancellationContext.cancel(QueryCancellationReason.EXECUTION_TIMEOUT);
            throw exception;
        }
        ensureExecutionActive(deadline, cancellationContext);
        validateReaderResult(definition, validated, readResult);
        // 结果校验可能消耗时间；在构造成功响应前再次检查，避免校验期间已观察到的取消请求被忽略。
        ensureExecutionActive(deadline, cancellationContext);

        return new QueryExecutionResult(
                plan.queryId(), plan.queryVersion(), plan.datasetId(), plan.datasetVersionId(),
                plan.publicationId(), plan.pointerRevision(), plan.pageNumber(), plan.pageSize(),
                readResult.rows(), readResult.totalRows());
    }

    private static void ensureExecutionActive(
            QueryExecutionDeadline deadline, QueryCancellationContext cancellationContext) {
        // 先尊重已经记录的取消原因，避免迟到的 Deadline 覆盖先发生的客户端断开等取消语义。
        if (cancellationContext.isCancellationRequested()) {
            throw new QueryExecutionCancelledException(cancellationContext.reason());
        }
        if (deadline.isExpired()) {
            cancellationContext.cancel(QueryCancellationReason.EXECUTION_TIMEOUT);
            throw new QueryExecutionTimeoutException();
        }
    }

    private static void validateReaderResult(
            QueryDefinition definition,
            QueryRequestValidator.ValidatedQueryRequest request,
            PhysicalReadResult result
    ) {
        if (result.totalRows() > definition.executionLimits().maxResultRows()) {
            throw new ReaderContractViolationException("PhysicalReader returned a total row count above the query execution limit");
        }
        long expectedPageRows = expectedPageRowCount(request.pageNumber(), request.pageSize(), result.totalRows());
        if (result.rows().size() != expectedPageRows) {
            throw new ReaderContractViolationException(
                    "PhysicalReader returned an incomplete page: expected " + expectedPageRows
                            + " rows but received " + result.rows().size());
        }
        Set<String> expectedFields = new LinkedHashSet<>(definition.outputFieldIds());
        for (Map<String, Object> row : result.rows()) {
            if (!row.keySet().equals(expectedFields)) {
                throw new ReaderContractViolationException(
                        "PhysicalReader row fields do not exactly match the Query Definition projection");
            }
        }
    }

    /**
     * 根据准确总数计算当前页应返回的行数；超出末页的请求必须返回空页。
     */
    private static long expectedPageRowCount(int pageNumber, int pageSize, long totalRows) {
        long offset = ((long) pageNumber - 1L) * pageSize;
        return offset >= totalRows ? 0L : Math.min((long) pageSize, totalRows - offset);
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
            long expectedPageRows = expectedPageRowCount(pageNumber, pageSize, totalRows);
            if (rows.size() != expectedPageRows) {
                throw new IllegalArgumentException("query execution result does not contain the complete requested page");
            }
            rows = rows.stream()
                    .map(row -> {
                        if (row == null) {
                            throw new IllegalArgumentException("query execution result rows must not contain null elements");
                        }
                        return Collections.unmodifiableMap(new LinkedHashMap<>(row));
                    })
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

    /** 取消请求已到达协调层；不表示底层任务已停止或资源已回收。 */
    public static class QueryExecutionCancelledException extends RuntimeException {
        private final QueryCancellationReason reason;
        public QueryExecutionCancelledException(QueryCancellationReason reason) {
            super("Query execution cancellation was requested: " + Objects.requireNonNull(reason, "reason"));
            this.reason = reason;
        }
        public QueryCancellationReason reason() { return reason; }
    }

    /** Reader 在过滤后的总结果超过 Query Definition 上限时拒绝继续执行。 */
    public static class QueryResultLimitExceededException extends IllegalStateException {
        public QueryResultLimitExceededException(int maxResultRows) {
            super("Query result exceeds the configured maximum of " + maxResultRows + " rows");
        }
    }

    public static class ReaderContractViolationException extends IllegalStateException {
        public ReaderContractViolationException(String message) {
            super(message);
        }
    }
}
