package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 美团订单 ODS 行：26 列 SELECT 与既有 JSON 映射，原样下沉，不改业务规则。
 *
 * <p>由 {@code DorisWorkerOutputConfiguration} 在 Doris 启用时注册。</p>
 */
public class MeituanOrderOdsRowSource implements OdsRowTableSource {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code, poi_name,
                   raw_status, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_order
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    @Override
    public String table() {
        return OdsMeituanOrderRow.TABLE_NAME;
    }

    @Override
    public String selectSql() {
        return SELECT_SQL;
    }

    @Override
    public String toJson(ResultSet rs) throws SQLException {
        StringBuilder json = new StringBuilder(512);
        json.append('{');
        // 来源身份：DWD 需要它来记录 source_task_id / source_attempt_id。
        OdsRowJson.appendString(json, "task_id", rs.getString("task_id"));
        OdsRowJson.appendString(json, "attempt_id", rs.getString("attempt_id"));
        OdsRowJson.appendNumber(json, "fencing_token", rs.getLong("fencing_token"));
        OdsRowJson.appendNumber(json, "claim_generation", rs.getLong("claim_generation"));
        OdsRowJson.appendString(json, "callback_type", rs.getString("callback_type"));
        OdsRowJson.appendString(json, "order_id", rs.getString("order_id"));
        OdsRowJson.appendString(json, "source_app_id", rs.getString("source_app_id"));
        OdsRowJson.appendString(json, "poi_code", rs.getString("poi_code"));
        OdsRowJson.appendNullableString(json, "poi_name", rs.getString("poi_name"));
        OdsRowJson.appendString(json, "raw_status", rs.getString("raw_status"));
        OdsRowJson.appendString(json, "raw_pay_type", rs.getString("raw_pay_type"));
        OdsRowJson.appendString(json, "total_amount_yuan", rs.getString("total_amount_yuan"));
        OdsRowJson.appendString(json, "original_amount_yuan", rs.getString("original_amount_yuan"));
        OdsRowJson.appendString(json, "shipping_fee_yuan", rs.getString("shipping_fee_yuan"));
        OdsRowJson.appendNullableLong(json, "online_payment_cent",
                rs.getObject("online_payment_cent", Long.class));
        OdsRowJson.appendNullableLong(json, "poi_receive_cent",
                rs.getObject("poi_receive_cent", Long.class));
        OdsRowJson.appendNullableLong(json, "logistics_fee_cent",
                rs.getObject("logistics_fee_cent", Long.class));
        OdsRowJson.appendNullableLong(json, "platform_service_fee_cent",
                rs.getObject("platform_service_fee_cent", Long.class));
        OdsRowJson.appendNumber(json, "item_count", rs.getInt("item_count"));
        OdsRowJson.appendString(json, "order_created_at", rs.getString("order_created_at"));
        OdsRowJson.appendString(json, "source_event_at", rs.getString("source_event_at"));
        OdsRowJson.appendNullableString(json, "source_updated_at", rs.getString("source_updated_at"));
        OdsRowJson.appendString(json, "input_ref", rs.getString("input_ref"));
        OdsRowJson.appendString(json, "input_version", rs.getString("input_version"));
        OdsRowJson.appendString(json, "input_content_type", rs.getString("input_content_type"));
        // 最后一列：不加尾随逗号（前面每个 append 都会补 ','，因此这里单独处理）。
        json.append("\"raw_payload_sha256\":");
        String digest = rs.getString("raw_payload_sha256");
        if (digest == null) {
            json.append("null");
        } else {
            OdsRowJson.appendQuoted(json, digest);
        }
        json.append('}');
        return json.toString();
    }
}
