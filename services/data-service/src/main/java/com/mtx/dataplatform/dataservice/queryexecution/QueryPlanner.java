package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Builds a storage-neutral logical plan from a validated request and one exact published read context.
 *
 * <p>The planner never accepts caller-supplied physical identifiers and never emits SQL. Physical
 * locators come only from the publication snapshot; physical column names come only from the exact
 * Dataset Read Contract bound into that snapshot.</p>
 */
public final class QueryPlanner {

    private final QueryDefinitionContractValidator contractValidator;
    private final QueryDefinitionDigestCalculator definitionDigestCalculator = new QueryDefinitionDigestCalculator();
    private final QueryRequestValidator requestValidator = new QueryRequestValidator();

    public QueryPlanner() {
        this(new QueryDefinitionContractValidator());
    }

    QueryPlanner(QueryDefinitionContractValidator contractValidator) {
        this.contractValidator = Objects.requireNonNull(contractValidator, "contractValidator");
    }

    public LogicalQueryPlan plan(
            ResolvedDatasetReadContext readContext,
            QueryDefinition definition,
            QueryRequestValidator.ValidatedQueryRequest request
    ) {
        Objects.requireNonNull(readContext, "readContext");
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(request, "request");

        if (!readContext.contractIdentity().equals(definition.contractIdentity())) {
            throw new IllegalArgumentException("query definition is not bound to the resolved exact contract identity");
        }

        DatasetReadContract contract = readContext.contract();
        contractValidator.validate(definition, contract);
        // ValidatedQueryRequest is a public record, so callers can construct one without using the
        // request boundary. Re-resolve template IDs and revalidate values and limits at this trust boundary.
        QueryRequestValidator.ValidatedQueryRequest validatedRequest = requestValidator.validate(definition,
                new QueryRequestValidator.QueryRequest(request.parameterValues(),
                        request.filters().stream().map(QueryDefinition.FilterTemplate::templateId).toList(),
                        request.sorts().stream().map(QueryDefinition.SortTemplate::templateId).toList(),
                        request.pageNumber(), request.pageSize()));

        LogicalObjectDefinition logicalObject = contract.logicalObjects().stream()
                .filter(candidate -> candidate.logicalObjectId().equals(definition.logicalObjectId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("query definition references an unknown logical object"));

        Map<String, String> physicalColumns = logicalObject.physicalMapping().fieldColumns();
        List<PhysicalMember> members = readContext.snapshot().members().stream()
                .filter(member -> member.logicalObjectId().equals(definition.logicalObjectId()))
                .map(member -> new PhysicalMember(member.objectKey(), member.objectKind(), member.physicalLocator(),
                        member.physicalObjectVersion(), member.schemaDigest(), member.contentDigest(),
                        member.rowCount(), member.byteSize(), member.storageEngine(), member.storageProfileId()))
                .toList();
        if (members.isEmpty()) {
            throw new IllegalArgumentException("published snapshot has no members for the query logical object");
        }

        List<FieldBinding> projections = definition.outputFieldIds().stream()
                .map(fieldId -> new FieldBinding(fieldId, requirePhysicalColumn(physicalColumns, fieldId)))
                .toList();

        List<FilterBinding> filters = validatedRequest.filters().stream()
                .map(filter -> {
                    requireSelectedTemplate(definition.filterTemplates(), filter.templateId(), filter);
                    return new FilterBinding(filter.templateId(), filter.fieldId(),
                            requirePhysicalColumn(physicalColumns, filter.fieldId()),
                            filter.operator(), filter.parameterName());
                })
                .toList();

        List<SortBinding> sorts = validatedRequest.sorts().stream()
                .map(sort -> {
                    requireSelectedTemplate(definition.sortTemplates(), sort.templateId(), sort);
                    return new SortBinding(sort.templateId(), sort.fieldId(),
                            requirePhysicalColumn(physicalColumns, sort.fieldId()), sort.direction());
                })
                .toList();

        // 将计划绑定到唯一的物理 Manifest、完整读取契约和查询定义摘要，避免 Reader 依赖外部可变注册表补全身份。
        return new LogicalQueryPlan(
                definition.queryId(), definition.queryVersion(),
                readContext.snapshot().datasetId(), readContext.snapshot().datasetVersionId(),
                readContext.snapshot().publicationId(), readContext.snapshot().pointerRevision(),
                readContext.snapshot().manifestId(), readContext.snapshot().manifestDigest(),
                readContext.snapshot().manifestSchemaVersion(), readContext.contractIdentity(),
                QueryDefinitionDigestCalculator.PROFILE, definitionDigestCalculator.calculate(definition),
                definition.pagePolicy(), definition.executionLimits(),
                definition.logicalObjectId(), logicalObject.physicalMapping().physicalObjectName(),
                members, projections, filters, sorts, validatedRequest.parameterValues(),
                validatedRequest.pageNumber(), validatedRequest.pageSize());
    }

    private static String requirePhysicalColumn(Map<String, String> mapping, String fieldId) {
        String column = mapping.get(fieldId);
        if (column == null || column.isBlank()) {
            throw new IllegalArgumentException("exact contract has no physical mapping for field: " + fieldId);
        }
        return column;
    }

    private static <T> void requireSelectedTemplate(List<T> available, String templateId, T selected) {
        boolean exactMatch = available.stream().anyMatch(candidate ->
                candidate.equals(selected) && templateIdOf(candidate).equals(templateId));
        if (!exactMatch) {
            throw new IllegalArgumentException("validated request contains a template not owned by the query definition: "
                    + templateId);
        }
    }

    private static String templateIdOf(Object template) {
        if (template instanceof QueryDefinition.FilterTemplate filter) return filter.templateId();
        if (template instanceof QueryDefinition.SortTemplate sort) return sort.templateId();
        throw new IllegalArgumentException("unsupported query template type");
    }

    public record LogicalQueryPlan(
            String queryId,
            String queryVersion,
            String datasetId,
            String datasetVersionId,
            String publicationId,
            long pointerRevision,
            String manifestId,
            String manifestDigest,
            String manifestSchemaVersion,
            DatasetReadContractIdentity contractIdentity,
            String queryDigestProfile,
            String queryDigest,
            QueryDefinition.PagePolicy pagePolicy,
            QueryDefinition.ExecutionLimits executionLimits,
            String logicalObjectId,
            String physicalObjectName,
            List<PhysicalMember> members,
            List<FieldBinding> projections,
            List<FilterBinding> filters,
            List<SortBinding> sorts,
            Map<String, Object> parameterValues,
            int pageNumber,
            int pageSize
    ) {
        public LogicalQueryPlan {
            requireText(queryId, "queryId");
            requireText(queryVersion, "queryVersion");
            requireText(datasetId, "datasetId");
            requireText(datasetVersionId, "datasetVersionId");
            requireText(publicationId, "publicationId");
            requireText(manifestId, "manifestId");
            requireDigest(manifestDigest, "manifestDigest");
            requireText(manifestSchemaVersion, "manifestSchemaVersion");
            Objects.requireNonNull(contractIdentity, "contractIdentity");
            requireText(queryDigestProfile, "queryDigestProfile");
            requireDigest(queryDigest, "queryDigest");
            Objects.requireNonNull(pagePolicy, "pagePolicy");
            Objects.requireNonNull(executionLimits, "executionLimits");
            if (!QueryDefinitionDigestCalculator.PROFILE.equals(queryDigestProfile)) {
                throw new IllegalArgumentException("logical query plan uses an unsupported query digest profile");
            }
            if (!datasetId.equals(contractIdentity.datasetId())) {
                throw new IllegalArgumentException("logical query plan dataset does not match its contract identity");
            }
            requireText(logicalObjectId, "logicalObjectId");
            requireText(physicalObjectName, "physicalObjectName");
            Objects.requireNonNull(members, "members");
            Objects.requireNonNull(projections, "projections");
            Objects.requireNonNull(filters, "filters");
            Objects.requireNonNull(sorts, "sorts");
            members = List.copyOf(members);
            projections = List.copyOf(projections);
            filters = List.copyOf(filters);
            sorts = List.copyOf(sorts);
            parameterValues = QueryParameterValues.immutableCopy(parameterValues);
            if (pointerRevision < 1 || pageNumber < 1 || pageSize < 1
                    || pageSize > pagePolicy.maxPageSize()
                    || pageSize > executionLimits.maxResultRows()
                    || filters.size() > executionLimits.maxFilterCount()
                    || sorts.size() > executionLimits.maxSortCount()
                    || members.isEmpty() || projections.isEmpty()) {
                throw new IllegalArgumentException("logical query plan has invalid snapshot, paging, or execution bounds");
            }
        }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

        private static void requireDigest(String value, String name) {
            if (value == null || !value.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(name + " must be a lowercase SHA-256 digest");
            }
        }
    }

    public record PhysicalMember(
            String objectKey,
            String objectKind,
            String physicalLocator,
            String physicalObjectVersion,
            String schemaDigest,
            String contentDigest,
            Long rowCount,
            Long byteSize,
            String storageEngine,
            String storageProfileId
    ) {
        public PhysicalMember(String objectKey, String objectKind, String physicalLocator,
                              String physicalObjectVersion, String schemaDigest, String contentDigest,
                              Long rowCount, Long byteSize) {
            this(objectKey, objectKind, physicalLocator, physicalObjectVersion, schemaDigest,
                    contentDigest, rowCount, byteSize, null, null);
        }
    }

    public record FieldBinding(String fieldId, String physicalColumn) { }

    public record FilterBinding(
            String templateId,
            String fieldId,
            String physicalColumn,
            com.mtx.dataplatform.contracts.QueryCapability.FilterOperator operator,
            String parameterName
    ) { }

    public record SortBinding(
            String templateId,
            String fieldId,
            String physicalColumn,
            QueryDefinition.SortDirection direction
    ) { }
}
