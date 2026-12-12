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

    @Autowired
    public QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            PhysicalReaderRegistry physicalReaderRegistry
    ) {
        this(publishedDatasetResolver, queryDefinitionResolver,
                Objects.requireNonNull(physicalReaderRegistry, "physicalReaderRegistry")::resolve);
    }

    QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            Supplier<PhysicalReader> physicalReaderSupplier
    ) {
        this(publishedDatasetResolver, queryDefinitionResolver, plan -> physicalReaderSupplier.get());
    }

    QueryExecutionService(
            PublishedDatasetReadResolutionService publishedDatasetResolver,
            QueryDefinitionResolver queryDefinitionResolver,
            Function<QueryPlanner.LogicalQueryPlan, PhysicalReader> physicalReaderResolver
    ) {
        this.publishedDatasetResolver = Objects.requireNonNull(publishedDatasetResolver, "publishedDatasetResolver");
        this.queryDefinitionResolver = Objects.requireNonNull(queryDefinitionResolver, "queryDefinitionResolver");
        this.physicalReaderResolver = Objects.requireNonNull(physicalReaderResolver, "physicalReaderResolver");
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
        requireText(datasetId, "datasetId");
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        Objects.requireNonNull(request, "request");

        // Resolve the publication first so every subsequent step is bound to one immutable snapshot.
        ResolvedDatasetReadContext readContext = publishedDatasetResolver.resolveContext(datasetId);
        if (!datasetId.equals(readContext.snapshot().datasetId())) {
            throw new IllegalStateException("resolved published snapshot belongs to another dataset");
        }

        QueryDefinition definition = queryDefinitionResolver.resolveExact(datasetId, queryId, queryVersion);
        if (!queryId.equals(definition.queryId())
                || !queryVersion.equals(definition.queryVersion())
                || !datasetId.equals(definition.contractIdentity().datasetId())) {
            throw new IllegalStateException("resolved Query Definition does not match the requested exact identity");
        }
        if (!readContext.contractIdentity().equals(definition.contractIdentity())) {
            throw new QueryDefinitionBindingException("Query Definition is not bound to the exact published read contract");
        }

        QueryRequestValidator.ValidatedQueryRequest validated = requestValidator.validate(definition, request);
        QueryPlanner.LogicalQueryPlan plan = planner.plan(readContext, definition, validated);

        PhysicalReader reader = physicalReaderResolver.apply(plan);
        if (reader == null) {
            throw new PhysicalReaderUnavailableException();
        }
        PhysicalReadResult readResult = Objects.requireNonNull(reader.read(plan), "physical reader result");
        validateReaderResult(definition, validated, readResult);

        return new QueryExecutionResult(
                plan.queryId(), plan.queryVersion(), plan.datasetId(), plan.datasetVersionId(),
                plan.publicationId(), plan.pointerRevision(), plan.pageNumber(), plan.pageSize(),
                readResult.rows(), readResult.totalRows());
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

    public static class ReaderContractViolationException extends IllegalStateException {
        public ReaderContractViolationException(String message) {
            super(message);
        }
    }
}
