package com.mtx.dataplatform.dataservice.queryexecution.reader;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
/** Storage adapter boundary. It receives governed plans, never caller-authored SQL or physical identifiers. */
public interface PhysicalReader {
    PhysicalReadResult read(QueryPlanner.LogicalQueryPlan plan);
}