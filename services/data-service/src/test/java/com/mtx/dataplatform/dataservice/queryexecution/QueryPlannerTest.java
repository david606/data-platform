package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryPlannerTest {

    private static final String DIGEST = "a".repeat(64);
    private static final String SCHEMA = "b".repeat(64);

    private final QueryPlanner planner = new QueryPlanner();

    @Test
    void shouldResolveOnlyContractOwnedFieldsAndSnapshotMembersIntoLogicalPlan() {
        var context = context();
        var definition = definition(context.contractIdentity());
        var request = new QueryRequestValidator().validate(definition,
                new QueryRequestValidator.QueryRequest(Map.of("orderId", "A-100"),
                        List.of("by-order"), List.of("by-created"), 1, 25));

        QueryPlanner.LogicalQueryPlan plan = planner.plan(context, definition, request);

        assertThat(plan.datasetVersionId()).isEqualTo("dataset-version-7");
        assertThat(plan.publicationId()).isEqualTo("publication-7");
        assertThat(plan.pointerRevision()).isEqualTo(7L);
        assertThat(plan.manifestId()).isEqualTo("manifest-7");
        assertThat(plan.manifestDigest()).isEqualTo(DIGEST);
        assertThat(plan.manifestSchemaVersion()).isEqualTo("1");
        assertThat(plan.contractIdentity()).isEqualTo(context.contractIdentity());
        assertThat(plan.queryDigestProfile()).isEqualTo(
                com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator.PROFILE);
        assertThat(plan.queryDigest()).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(plan.pagePolicy()).isEqualTo(definition.pagePolicy());
        assertThat(plan.executionLimits()).isEqualTo(definition.executionLimits());
        assertThat(plan.physicalObjectName()).isEqualTo("ods_order");
        assertThat(plan.members()).extracting(QueryPlanner.PhysicalMember::physicalLocator)
                .containsExactly("doris://poc/orders-part-1", "doris://poc/orders-part-2");
        assertThat(plan.projections()).containsExactly(
                new QueryPlanner.FieldBinding("field.order-id", "order_id"),
                new QueryPlanner.FieldBinding("field.created-at", "created_at"));
        assertThat(plan.filters()).containsExactly(new QueryPlanner.FilterBinding(
                "by-order", "field.order-id", "order_id",
                QueryCapability.FilterOperator.EQUALS, "orderId"));
        assertThat(plan.sorts()).containsExactly(new QueryPlanner.SortBinding(
                "by-created", "field.created-at", "created_at", QueryDefinition.SortDirection.DESC));
        assertThat(plan.parameterValues()).containsEntry("orderId", "A-100");
        assertThat(plan.pageNumber()).isEqualTo(1);
        assertThat(plan.pageSize()).isEqualTo(25);
    }

    @Test
    void shouldRejectDefinitionBoundToAnotherExactContract() {
        var context = context();
        var wrongIdentity = new DatasetReadContractIdentity(
                "orders", "orders-read", "v2", "schema-v2", "c".repeat(64));
        var definition = definition(wrongIdentity);
        var request = new QueryRequestValidator().validate(definition,
                new QueryRequestValidator.QueryRequest(Map.of("orderId", "A"),
                        List.of(), List.of(), 1, 20));

        assertThatThrownBy(() -> planner.plan(context, definition, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exact contract identity");
    }

    @Test
    void shouldRejectSelectedTemplateNotOwnedByDefinition() {
        var context = context();
        var definition = definition(context.contractIdentity());
        var forged = new QueryRequestValidator.ValidatedQueryRequest(
                Map.of("orderId", "A"),
                List.of(new QueryDefinition.FilterTemplate("forged", "field.order-id",
                        QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(), 1, 20);

        assertThatThrownBy(() -> planner.plan(context, definition, forged))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown filter template");
    }


    @Test
    void shouldRevalidateDirectlyConstructedValidatedRequestBeforePlanning() {
        var context = context();
        var definition = definition(context.contractIdentity());
        var forged = new QueryRequestValidator.ValidatedQueryRequest(
                Map.of("orderId", 123), List.of(definition.filterTemplates().getFirst()),
                List.of(), 1, 20);

        assertThatThrownBy(() -> planner.plan(context, definition, forged))
                .isInstanceOf(QueryRequestValidator.QueryRequestValidationException.class)
                .hasMessageContaining("invalid type");
    }

    @Test
    void shouldRejectDirectlyConstructedValidatedRequestOutsidePageLimits() {
        var context = context();
        var definition = definition(context.contractIdentity());
        var forged = new QueryRequestValidator.ValidatedQueryRequest(
                Map.of("orderId", "A"), List.of(), List.of(), 1, 101);

        assertThatThrownBy(() -> planner.plan(context, definition, forged))
                .isInstanceOf(QueryRequestValidator.QueryRequestValidationException.class)
                .hasMessageContaining("pageSize");
    }

    @Test
    void shouldDeepFreezeNestedParameterValuesInLogicalPlan() {
        var context = context();
        var definition = new QueryDefinition("orders.search", "v1", context.contractIdentity(), "orders",
                List.of("field.order-id", "field.created-at"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "criteria", FieldDefinition.LogicalType.JSON, true, null, null)),
                List.of(), List.of(), new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0));
        var nested = new java.util.ArrayList<Object>();
        nested.add("before");
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("items", nested);
        var request = new QueryRequestValidator().validate(definition,
                new QueryRequestValidator.QueryRequest(Map.of("criteria", payload), List.of(), List.of(), 1, 20));
        nested.add("after");

        var plan = planner.plan(context, definition, request);
        var captured = (Map<?, ?>) plan.parameterValues().get("criteria");
        assertThat((List<?>) captured.get("items")).hasSize(1);
        assertThat(((List<?>) captured.get("items")).get(0)).isEqualTo("before");
        assertThatThrownBy(() -> ((List<Object>) captured.get("items")).add("mutate"))
                .isInstanceOf(UnsupportedOperationException.class);
    }


    @Test
    void shouldRejectPlanWhoseDatasetDoesNotMatchContractIdentity() {
        var valid = plannedQuery();
        var mismatchedIdentity = new DatasetReadContractIdentity(
                "another-dataset", "orders-read", "v1", "schema-v1", DIGEST);

        assertThatThrownBy(() -> copyPlan(valid, "orders", mismatchedIdentity,
                valid.pageSize(), valid.filters(), valid.sorts()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match its contract identity");
    }

    @Test
    void shouldRejectDirectlyConstructedPlanOutsidePageAndResultLimits() {
        var valid = plannedQuery();

        assertThatThrownBy(() -> copyPlan(valid, valid.datasetId(), valid.contractIdentity(),
                101, valid.filters(), valid.sorts()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execution bounds");
    }

    @Test
    void shouldRejectDirectlyConstructedPlanExceedingFilterAndSortLimits() {
        var valid = plannedQuery();
        var tooManyFilters = List.of(
                valid.filters().getFirst(),
                new QueryPlanner.FilterBinding("second", "field.order-id", "order_id",
                        QueryCapability.FilterOperator.EQUALS, "orderId"),
                new QueryPlanner.FilterBinding("third", "field.order-id", "order_id",
                        QueryCapability.FilterOperator.EQUALS, "orderId"));

        assertThatThrownBy(() -> copyPlan(valid, valid.datasetId(), valid.contractIdentity(),
                valid.pageSize(), tooManyFilters, valid.sorts()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execution bounds");

        var tooManySorts = List.of(
                valid.sorts().getFirst(),
                new QueryPlanner.SortBinding("second", "field.created-at", "created_at",
                        QueryDefinition.SortDirection.ASC),
                new QueryPlanner.SortBinding("third", "field.created-at", "created_at",
                        QueryDefinition.SortDirection.DESC));

        assertThatThrownBy(() -> copyPlan(valid, valid.datasetId(), valid.contractIdentity(),
                valid.pageSize(), valid.filters(), tooManySorts))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execution bounds");
    }

    private static QueryPlanner.LogicalQueryPlan plannedQuery() {
        var context = context();
        var definition = definition(context.contractIdentity());
        var request = new QueryRequestValidator().validate(definition,
                new QueryRequestValidator.QueryRequest(Map.of("orderId", "A-100"),
                        List.of("by-order"), List.of("by-created"), 1, 25));
        return new QueryPlanner().plan(context, definition, request);
    }

    private static QueryPlanner.LogicalQueryPlan copyPlan(
            QueryPlanner.LogicalQueryPlan source,
            String datasetId,
            DatasetReadContractIdentity contractIdentity,
            int pageSize,
            List<QueryPlanner.FilterBinding> filters,
            List<QueryPlanner.SortBinding> sorts
    ) {
        return new QueryPlanner.LogicalQueryPlan(
                source.queryId(), source.queryVersion(), datasetId, source.datasetVersionId(),
                source.publicationId(), source.pointerRevision(), source.manifestId(),
                source.manifestDigest(), source.manifestSchemaVersion(), contractIdentity,
                source.queryDigestProfile(), source.queryDigest(), source.pagePolicy(),
                source.executionLimits(), source.logicalObjectId(), source.physicalObjectName(),
                source.members(), source.projections(), filters, sorts, source.parameterValues(),
                source.pageNumber(), pageSize);
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity) {
        return new QueryDefinition("orders.search", "v1", identity, "orders",
                List.of("field.order-id", "field.created-at"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId", FieldDefinition.LogicalType.STRING, true, 32, null)),
                List.of(new QueryDefinition.FilterTemplate("by-order", "field.order-id",
                        QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(new QueryDefinition.SortTemplate("by-created", "field.created-at",
                        QueryDefinition.SortDirection.DESC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 2, 2));
    }

    private static ResolvedDatasetReadContext context() {
        var identity = new DatasetReadContractIdentity("orders", "orders-read", "v1", "schema-v1", DIGEST);
        var fields = List.of(
                new FieldDefinition("field.order-id", "orderId", FieldDefinition.LogicalType.STRING,
                        false, null, null),
                new FieldDefinition("field.created-at", "createdAt", FieldDefinition.LogicalType.TIMESTAMP,
                        false, null, null));
        var object = new LogicalObjectDefinition("orders", fields,
                new PhysicalMapping("ods_order", SCHEMA,
                        Map.of("field.order-id", "order_id", "field.created-at", "created_at")));
        var capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false,
                        Set.of(QueryCapability.FilterOperator.EQUALS)),
                "field.created-at", new QueryCapability.FieldCapability(true, true, Set.of())));
        var contract = new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                "JCS-SHA256/1", List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion"));
        var members = List.of(
                member("part-1", "doris://poc/orders-part-1"),
                member("part-2", "doris://poc/orders-part-2"));
        var snapshot = new PublishedDatasetSnapshot("orders", "dataset-version-7", "v7",
                "publication-7", "PUBLISH", 7L, "manifest-7", DIGEST, "1", 1L,
                "schema-v1", "orders-read", "v1", DIGEST, 2,
                LocalDateTime.parse("2026-12-12T08:00:00"), members);
        return new ResolvedDatasetReadContext(snapshot, contract, identity);
    }

    private static PublishedDatasetSnapshot.Member member(String key, String locator) {
        return new PublishedDatasetSnapshot.Member(key, "orders", "TABLE", locator,
                "object-v1", SCHEMA, null, 100L, 2048L);
    }
}
