package com.mtx.dataplatform.workerruntime.execution.ods;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 一张 ODS 物理表的只读列集：固定 SELECT 与行到 JSON 的映射。
 *
 * <p>{@link OdsRowReader} 按表名查找本接口实现，不再按表维护业务分支。
 * SQL 必须写死本表物理名，不得用调用方表名拼接。</p>
 */
public interface OdsRowTableSource {

    /** 物理表名，与 {@code ods-row://} 中的表段一致。 */
    String table();

    /** 绑定 Claim 四元组的固定 SELECT。 */
    String selectSql();

    /**
     * 把当前结果行序列化为规范化 JSON。
     *
     * <p>字段顺序、NULL 表达、数字类型与转义必须与既有 Reader 行为一致。</p>
     */
    String toJson(ResultSet resultSet) throws SQLException;
}
