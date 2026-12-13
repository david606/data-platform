package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;

/**
 * 受治理逻辑计划的存储读取边界。调用方不得传入自编 SQL。
 *
 * <p>{@code deadline} 必须是执行入口创建、并经 Definition timeout 收紧后的那一份预算。
 * 实现要在建立连接或提交查询之前检查剩余预算；预算耗尽时抛出
 * {@code QueryExecutionTimeoutException}，不得继续访问存储。
 * 收到 Deadline 只表示预算已传递，不表示 JDBC 查询超时已配置，
 * 也不表示 {@code Statement.cancel} 或服务端停止执行已经发生。
 * 物理 locator 不能用来选择连接或凭据；连接路由只看 Storage Profile。
 * {@code plan.executionLimits().maxResultRows()} 是过滤后、分页前的结果总行数上限；
 * 超过上限必须失败，不能截断后伪报 totalRows，也不能在内存中继续累积超限行。
 */
public interface PhysicalReader {

    PhysicalReadResult read(QueryPlanner.LogicalQueryPlan plan, QueryExecutionDeadline deadline,
                            QueryCancellationContext cancellationContext);
}
