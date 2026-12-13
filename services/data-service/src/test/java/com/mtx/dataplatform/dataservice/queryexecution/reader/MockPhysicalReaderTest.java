package com.mtx.dataplatform.dataservice.queryexecution.reader;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
class MockPhysicalReaderTest {
    @Test void shouldFilterAcrossMembersSortPageAndProjectLogicalFieldIds() {
        var plan = plan(List.of(
                new QueryPlanner.FilterBinding("active","field.active","active",QueryCapability.FilterOperator.EQUALS,"active"),
                new QueryPlanner.FilterBinding("min","field.amount","amount",QueryCapability.FilterOperator.GREATER_THAN_OR_EQUAL,"minimum")),
                List.of(new QueryPlanner.SortBinding("by-amount","field.amount","amount",QueryDefinition.SortDirection.DESC)),
                Map.of("active",true,"minimum",10),1,2);
        var reader = new MockPhysicalReader(Map.of("member://one",List.of(row("A",true,12),row("B",true,25)),
                "member://two",List.of(row("C",true,18),row("D",false,99))));
        var result = reader.read(plan, openDeadline(), new QueryCancellationContext());
        assertThat(result.totalRows()).isEqualTo(3);
        assertThat(result.rows()).containsExactly(Map.of("field.id","B","field.amount",25),Map.of("field.id","C","field.amount",18));
    }
    @Test void shouldReturnEmptyOutOfRangePageAndKeepFilteredTotal() {
        var result = new MockPhysicalReader(Map.of("member://one",List.of(row("A",true,1)),
                "member://two",List.of(row("B",true,2)))).read(plan(List.of(),List.of(),Map.of(),3,2), openDeadline(), new QueryCancellationContext());
        assertThat(result.rows()).isEmpty(); assertThat(result.totalRows()).isEqualTo(2);
    }
    @Test void shouldSupportInAndUnaryNullFilters() {
        var in = plan(List.of(new QueryPlanner.FilterBinding("ids","field.id","id",QueryCapability.FilterOperator.IN,"ids")),
                List.of(),Map.of("ids",List.of("A","C")),1,10);
        var inResult = new MockPhysicalReader(Map.of("member://one",List.of(row("A",true,1),row("B",true,2)),
                "member://two",List.of(row("C",true,3)))).read(in, openDeadline(), new QueryCancellationContext());
        assertThat(inResult.totalRows()).isEqualTo(2);
        var isNull = plan(List.of(new QueryPlanner.FilterBinding("null","field.amount","amount",QueryCapability.FilterOperator.IS_NULL,null)),
                List.of(),Map.of(),1,10);
        var nullResult = new MockPhysicalReader(Map.of("member://one",List.of(row("A",true,null)),
                "member://two",List.of(row("B",true,2)))).read(isNull, openDeadline(), new QueryCancellationContext());
        assertThat(nullResult.rows()).containsExactly(rowResult("A",null));
    }
    @Test void shouldRejectMissingMemberData() {
        assertThatThrownBy(() -> new MockPhysicalReader(Map.of()).read(
                plan(List.of(),List.of(),Map.of(),1,10), openDeadline(), new QueryCancellationContext()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing for planned member");
    }
    @Test void shouldRejectIncomparableOrderedValues() {
        var p = plan(List.of(new QueryPlanner.FilterBinding("greater","field.amount","amount",QueryCapability.FilterOperator.GREATER_THAN,"minimum")),
                List.of(),Map.of("minimum","ten"),1,10);
        var reader = new MockPhysicalReader(Map.of("member://one",List.of(row("A",true,12)),"member://two",List.of()));
        assertThatThrownBy(() -> reader.read(p, openDeadline(), new QueryCancellationContext()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cannot compare values");
    }

    /** 超过过滤后总结果上限时必须失败，且不能把截断结果伪装成完整分页结果。 */
    @Test void shouldRejectMatchedRowsAboveExecutionResultLimit() {
        var reader = new MockPhysicalReader(Map.of("member://one", List.of(
                row("A", true, 10), row("B", true, 20), row("C", true, 30))));
        assertThatThrownBy(() -> reader.read(
                plan(List.of(), List.of(), Map.of(), 1, 2, 2), openDeadline(), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.QueryResultLimitExceededException.class)
                .hasMessageContaining("maximum of 2 rows");
    }

    /** 上限允许精确命中；分页 totalRows 仍表示过滤后、分页前的准确总数。 */
    @Test void shouldAllowMatchedRowsExactlyAtExecutionResultLimit() {
        var reader = new MockPhysicalReader(Map.of(
                "member://one", List.of(row("A", true, 10), row("B", true, 20)),
                "member://two", List.of()));
        var result = reader.read(plan(List.of(), List.of(), Map.of(), 1, 2, 2),
                openDeadline(), new QueryCancellationContext());
        assertThat(result.totalRows()).isEqualTo(2);
        assertThat(result.rows()).hasSize(2);
    }

    /** 预算在入口已耗尽时不得按 locator 取合成行；否则会先抛出缺数异常。 */
    @Test void shouldRejectExpiredBudgetBeforeReadingMemberRows() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(1), clock::get);
        clock.set(Duration.ofMillis(1).toNanos());
        assertThatThrownBy(() -> new MockPhysicalReader(Map.of()).read(
                plan(List.of(), List.of(), Map.of(), 1, 10), deadline, new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class)
                .hasMessageContaining("time budget");
    }

    /** 扫描期间预算耗尽时，Reader 必须在继续处理下一行前停止。 */
    @Test void shouldStopScanningWhenDeadlineExpiresDuringMemberRows() {
        AtomicLong clockReads = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(1), () ->
                clockReads.incrementAndGet() >= 4 ? Duration.ofMillis(1).toNanos() : 0L);
        var reader = new MockPhysicalReader(Map.of(
                "member://one", List.of(row("A", true, 10), row("B", true, 20))));
        assertThatThrownBy(() -> reader.read(
                plan(List.of(), List.of(), Map.of(), 1, 10), deadline, new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class)
                .hasMessageContaining("time budget");
        assertThat(clockReads.get()).isGreaterThanOrEqualTo(4);
    }

    private static QueryExecutionDeadline openDeadline() {
        return QueryExecutionDeadline.start(Duration.ofSeconds(5), () -> 0L);
    }
    private static QueryPlanner.LogicalQueryPlan plan(List<QueryPlanner.FilterBinding> filters,List<QueryPlanner.SortBinding> sorts,
            Map<String,Object> params,int page,int size) {
        return plan(filters, sorts, params, page, size, 100);
    }

    private static QueryPlanner.LogicalQueryPlan plan(List<QueryPlanner.FilterBinding> filters,List<QueryPlanner.SortBinding> sorts,
            Map<String,Object> params,int page,int size,int maxResultRows) {
        return new QueryPlanner.LogicalQueryPlan("orders.search", "v1", "orders", "version-1", "publication-1", 1,
                "manifest-1", "a".repeat(64), "1",
                new DatasetReadContractIdentity("orders", "orders-read", "v1", "schema-v1", "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(maxResultRows, 3000, 2, 2),
                "orders", "ods_orders",
                List.of(member("part-1","member://one"),member("part-2","member://two")),
                List.of(new QueryPlanner.FieldBinding("field.id","id"),new QueryPlanner.FieldBinding("field.amount","amount")),
                filters,sorts,params,page,size);
    }
    private static QueryPlanner.PhysicalMember member(String key,String locator) {
        return new QueryPlanner.PhysicalMember(key,"TABLE",locator,"v1","a".repeat(64),null,null,null);
    }
    private static Map<String,Object> row(String id,boolean active,Integer amount) {
        var m=new LinkedHashMap<String,Object>(); m.put("id",id);m.put("active",active);m.put("amount",amount);return m;
    }
    private static Map<String,Object> rowResult(String id,Integer amount) {
        var m=new LinkedHashMap<String,Object>();m.put("field.id",id);m.put("field.amount",amount);return m;
    }
}