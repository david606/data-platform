package com.mtx.dataplatform.dataservice.queryexecution.reader;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
/**
 * 按计划成员 locator 读取合成行的测试 Reader，不打开数据库。
 * locator 只作为合成数据的键，不用于选择连接或凭据。
 * 收到 Deadline 只表示调用方传入了预算；本类不配置 JDBC 超时，也不执行查询取消。
 */
public final class MockPhysicalReader implements PhysicalReader {
    private final Map<String,List<Map<String,Object>>> rowsByMember;
    public MockPhysicalReader(Map<String,List<Map<String,Object>>> rowsByMember) {
        Objects.requireNonNull(rowsByMember, "rowsByMember");
        Map<String,List<Map<String,Object>>> copy = new LinkedHashMap<>();
        rowsByMember.forEach((locator, rows) -> {
            if (locator == null || locator.isBlank()) throw new IllegalArgumentException("blank member locator");
            Objects.requireNonNull(rows, "mock rows");
            copy.put(locator, rows.stream().map(row ->
                    Collections.unmodifiableMap(new LinkedHashMap<>(row))).toList());
        });
        this.rowsByMember = Map.copyOf(copy);
    }
    @Override
    public PhysicalReadResult read(QueryPlanner.LogicalQueryPlan plan, QueryExecutionDeadline deadline,
                                  QueryCancellationContext cancellationContext) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(cancellationContext, "cancellationContext");
        if (cancellationContext.isCancellationRequested()) {
            throw new QueryExecutionService.QueryExecutionCancelledException(cancellationContext.reason());
        }
        // 读取合成行之前检查剩余预算。预算耗尽时不得继续按 locator 取数，也没有连接可以创建。
        // 这里不设置 JDBC 超时，不调用 Statement.cancel，不能证明服务端查询已停止或连接已归还连接池。
        if (deadline.isExpired()) {
            throw new QueryExecutionService.QueryExecutionTimeoutException();
        }
        List<Map<String,Object>> matched = new ArrayList<>();
        for (QueryPlanner.PhysicalMember member : plan.members()) {
            ensureActive(deadline, cancellationContext);
            List<Map<String,Object>> rows = rowsByMember.get(member.physicalLocator());
            if (rows == null) throw new IllegalArgumentException("mock data is missing for planned member: " + member.objectKey());
            for (Map<String,Object> row : rows) {
                ensureActive(deadline, cancellationContext);
                boolean matches = matches(plan, row, deadline, cancellationContext);
                ensureActive(deadline, cancellationContext);
                if (matches) {
                    // 只保留上限内的匹配行；发现第 N+1 行立即失败，避免排序和分页前无界累积。
                    if (matched.size() >= plan.executionLimits().maxResultRows()) {
                        throw new QueryExecutionService.QueryResultLimitExceededException(
                                plan.executionLimits().maxResultRows());
                    }
                    matched.add(row);
                }
            }
        }
        ensureActive(deadline, cancellationContext);
        Comparator<Map<String,Object>> order = comparator(plan.sorts(), deadline, cancellationContext);
        if (order != null) matched.sort(order);
        ensureActive(deadline, cancellationContext);
        long total = matched.size();
        long offset = ((long) plan.pageNumber() - 1L) * plan.pageSize();
        if (offset >= total) return new PhysicalReadResult(List.of(), total);
        int from = Math.toIntExact(offset), to = (int) Math.min(total, offset + plan.pageSize());
        List<Map<String,Object>> projected = new ArrayList<>();
        for (Map<String,Object> row : matched.subList(from, to)) {
            ensureActive(deadline, cancellationContext);
            Map<String,Object> output = new LinkedHashMap<>();
            for (QueryPlanner.FieldBinding field : plan.projections()) {
                ensureActive(deadline, cancellationContext);
                output.put(field.fieldId(), row.get(field.physicalColumn()));
            }
            ensureActive(deadline, cancellationContext);
            projected.add(output);
        }
        ensureActive(deadline, cancellationContext);
        return new PhysicalReadResult(projected, total);
    }

    /** 在模拟读取的各处理边界同时检查预算与取消请求，避免长循环继续消耗已失效请求的资源。 */
    private static void ensureActive(QueryExecutionDeadline deadline, QueryCancellationContext cancellationContext) {
        if (cancellationContext.isCancellationRequested()) {
            throw new QueryExecutionService.QueryExecutionCancelledException(cancellationContext.reason());
        }
        if (deadline.isExpired()) {
            cancellationContext.cancel(com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationReason.EXECUTION_TIMEOUT);
            throw new QueryExecutionService.QueryExecutionTimeoutException();
        }
    }

    private static boolean matches(
            QueryPlanner.LogicalQueryPlan plan,
            Map<String,Object> row,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        for (QueryPlanner.FilterBinding f : plan.filters()) {
            ensureActive(deadline, cancellationContext);
            Object actual = row.get(f.physicalColumn());
            Object expected = f.parameterName() == null ? null : plan.parameterValues().get(f.parameterName());
            boolean ok = switch (f.operator()) {
                case IS_NULL -> actual == null;
                case IS_NOT_NULL -> actual != null;
                case EQUALS -> Objects.equals(actual, expected);
                case NOT_EQUALS -> !Objects.equals(actual, expected);
                case IN -> ((List<?>) expected).contains(actual);
                case PREFIX -> actual instanceof String s && expected instanceof String p && s.startsWith(p);
                case GREATER_THAN -> compare(actual, expected) > 0;
                case GREATER_THAN_OR_EQUAL -> compare(actual, expected) >= 0;
                case LESS_THAN -> compare(actual, expected) < 0;
                case LESS_THAN_OR_EQUAL -> compare(actual, expected) <= 0;
            };
            ensureActive(deadline, cancellationContext);
            if (!ok) return false;
        }
        return true;
    }
    private static Comparator<Map<String,Object>> comparator(
            List<QueryPlanner.SortBinding> sorts,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        if (sorts.isEmpty()) return null;
        return (a,b) -> {
            ensureActive(deadline, cancellationContext);
            for (QueryPlanner.SortBinding s : sorts) {
                ensureActive(deadline, cancellationContext);
                int c = compareNullable(a.get(s.physicalColumn()), b.get(s.physicalColumn()));
                ensureActive(deadline, cancellationContext);
                if (s.direction() == QueryDefinition.SortDirection.DESC) c = -c;
                if (c != 0) return c;
            }
            return 0;
        };
    }
    private static int compareNullable(Object a, Object b) {
        if (a == b) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        return compare(a,b);
    }
    @SuppressWarnings({"rawtypes","unchecked"})
    private static int compare(Object a, Object b) {
        if (a == null || b == null) throw new IllegalArgumentException("ordered comparisons do not accept null");
        if (a instanceof Number x && b instanceof Number y) return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString()));
        if ((a instanceof String && b instanceof String) || (a instanceof Boolean && b instanceof Boolean)
                || (a instanceof LocalDate && b instanceof LocalDate) || (a instanceof LocalDateTime && b instanceof LocalDateTime)
                || (a instanceof Instant && b instanceof Instant) || (a instanceof OffsetDateTime && b instanceof OffsetDateTime))
            return ((Comparable)a).compareTo(b);
        throw new IllegalArgumentException("mock reader cannot compare values of types " + a.getClass().getSimpleName() + " and " + b.getClass().getSimpleName());
    }
}