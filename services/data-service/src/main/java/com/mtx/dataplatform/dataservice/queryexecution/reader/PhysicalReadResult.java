package com.mtx.dataplatform.dataservice.queryexecution.reader;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
/** Immutable page and post-filter, pre-pagination row count. */
public record PhysicalReadResult(List<Map<String,Object>> rows, long totalRows) {
    public PhysicalReadResult {
        Objects.requireNonNull(rows, "rows");
        if (totalRows < 0 || rows.size() > totalRows) throw new IllegalArgumentException("invalid read result counts");
        rows = rows.stream().map(row -> Collections.unmodifiableMap(new LinkedHashMap<>(row))).toList();
    }
}