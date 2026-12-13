package com.mtx.dataplatform.dataservice.queryexecution.reader;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 物理读取器返回的分页数据，以及过滤后、分页前的准确总行数。
 *
 * <p>这里只保证行集合与每行字段映射不可变；字段值允许为 null，以表达存储层的 NULL 值。</p>
 */
public record PhysicalReadResult(List<Map<String, Object>> rows, long totalRows) {

    public PhysicalReadResult {
        Objects.requireNonNull(rows, "rows");
        if (totalRows < 0 || rows.size() > totalRows) {
            throw new IllegalArgumentException("invalid read result counts");
        }
        rows = rows.stream()
                .map(row -> {
                    if (row == null) {
                        throw new IllegalArgumentException("read result rows must not contain null elements");
                    }
                    return Collections.unmodifiableMap(new LinkedHashMap<>(row));
                })
                .toList();
    }
}
