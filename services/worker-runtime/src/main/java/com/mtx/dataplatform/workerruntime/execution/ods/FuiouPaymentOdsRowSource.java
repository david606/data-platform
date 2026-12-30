package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 富友支付推送 ODS 行：SELECT 与既有 JSON 映射原样下沉，不改业务规则。
 *
 * <p>由 {@code DorisWorkerOutputConfiguration} 在 Doris 启用时注册。</p>
 */
public class FuiouPaymentOdsRowSource implements OdsRowTableSource {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                   fy_settle, acnt_no_info_list, pay_amt, order_no, raw_json,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_fuiou_payment_push
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    @Override
    public String table() {
        return OdsFuiouPaymentPushRow.TABLE_NAME;
    }

    @Override
    public String selectSql() {
        return SELECT_SQL;
    }

    @Override
    public String toJson(ResultSet rs) throws SQLException {
        StringBuilder json = new StringBuilder(512);
        json.append('{');
        OdsRowJson.appendString(json, "task_id", rs.getString("task_id"));
        OdsRowJson.appendString(json, "attempt_id", rs.getString("attempt_id"));
        OdsRowJson.appendNumber(json, "fencing_token", rs.getLong("fencing_token"));
        OdsRowJson.appendNumber(json, "claim_generation", rs.getLong("claim_generation"));
        OdsRowJson.appendString(json, "pay_ssn", rs.getString("pay_ssn"));
        OdsRowJson.appendString(json, "pay_tm", rs.getString("pay_tm"));
        OdsRowJson.appendString(json, "mchnt_cd", rs.getString("mchnt_cd"));
        OdsRowJson.appendString(json, "pay_state", rs.getString("pay_state"));
        OdsRowJson.appendNullableString(json, "source_pay_ssn", rs.getString("source_pay_ssn"));
        OdsRowJson.appendNullableString(json, "refund_tm", rs.getString("refund_tm"));
        OdsRowJson.appendNullableString(json, "refund_amt", rs.getString("refund_amt"));
        OdsRowJson.appendString(json, "fy_settle", rs.getString("fy_settle"));
        OdsRowJson.appendString(json, "acnt_no_info_list", rs.getString("acnt_no_info_list"));
        OdsRowJson.appendString(json, "pay_amt", rs.getString("pay_amt"));
        OdsRowJson.appendString(json, "order_no", rs.getString("order_no"));
        OdsRowJson.appendString(json, "raw_json", rs.getString("raw_json"));
        OdsRowJson.appendString(json, "input_ref", rs.getString("input_ref"));
        OdsRowJson.appendString(json, "input_version", rs.getString("input_version"));
        OdsRowJson.appendString(json, "input_content_type", rs.getString("input_content_type"));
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
