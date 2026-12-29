package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * 按 Claim 四元组从 Doris ODS 表读取<b>恰好一行</b>，并以规范化 JSON 返回。
 *
 * <p><b>为什么需要它</b>：Executor 原先只能读原始报文（{@code ingestion-record/.../raw-payload}），
 * 无法读 Doris 表。DWD 转换需要「读 ODS 一行 → 写 DWD 一行」，因此新增本读取器。</p>
 *
 * <p><b>安全边界</b>：</p>
 * <ol>
 *   <li>表名来自 {@link OdsRowReference} 的允许列表，不接受调用方任意字符串；</li>
 *   <li>SELECT 语句的表名与列名在代码中固定，Claim 四元组只作为绑定参数，不存在拼接；</li>
 *   <li>只读，不写任何表；</li>
 *   <li>返回 0 行 → 明确错误（不返回空对象）；返回多行 → 明确错误（不静默取第一行）。</li>
 * </ol>
 *
 * <p><b>与既有 Writer 的关系</b>：复用同一个 {@code dorisDataSource}，不创建第二套连接池。</p>
 */
public class OdsRowReader {

    /**
     * 固定列序，与 {@code OdsMeituanOrderRow.SCHEMA} 的业务列顺序一致。
     * 表名由调用方经 {@link OdsRowReference} 校验后传入，但列名在此固定。
     */
    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code, poi_name,
                   raw_status, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.%s
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    static final String SELECT_FUIOU_PAYMENT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                   fy_settle, acnt_no_info_list, pay_amt, order_no, raw_json,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_fuiou_payment_push
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private static final String TABLE_MEITUAN_ORDER = "ods_meituan_order";
    private static final String TABLE_FUIOU_PAYMENT = "ods_fuiou_payment_push";

    private final JdbcTemplate jdbc;

    public OdsRowReader(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource"));
    }

    OdsRowReader(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * 读取一行 ODS，返回其规范化 JSON 文本。
     *
     * @return 该行的 JSON 表示与其 SHA-256 摘要
     * @throws OdsRowNotFoundException   该 Claim 身份在 ODS 中不存在
     * @throws OdsRowAmbiguousException  同一身份命中多行（数据异常）
     */
    public ReadResult readOne(OdsRowReference reference) {
        Objects.requireNonNull(reference, "reference");
        final String sql;
        final org.springframework.jdbc.core.RowMapper<String> mapper;
        if (TABLE_MEITUAN_ORDER.equals(reference.table())) {
            sql = SELECT_SQL.formatted(reference.table());
            mapper = (rs, rowNum) -> toJson(rs);
        } else if (TABLE_FUIOU_PAYMENT.equals(reference.table())) {
            sql = SELECT_FUIOU_PAYMENT_SQL;
            mapper = (rs, rowNum) -> toFuiouPaymentJson(rs);
        } else {
            throw new IllegalArgumentException("ODS_ROW_TABLE_UNSUPPORTED:" + reference.table());
        }
        List<String> rows = jdbc.query(sql, mapper,
                reference.taskId(), reference.attemptId(),
                reference.fencingToken(), reference.claimGeneration());

        if (rows.isEmpty()) {
            throw new OdsRowNotFoundException(reference.toString());
        }
        if (rows.size() != 1) {
            throw new OdsRowAmbiguousException(reference.toString(), rows.size());
        }
        String json = rows.getFirst();
        return new ReadResult(json, sha256(json));
    }

    /**
     * 把一行 ODS 转成稳定 JSON。
     *
     * <p>字段顺序固定，NULL 写成 JSON {@code null}（不是空串、不是 0）。
     * 使用手写序列化而不是 Jackson，是为了让字节输出完全可控、摘要可复现。</p>
     */
    private static String toJson(java.sql.ResultSet rs) throws java.sql.SQLException {
        StringBuilder json = new StringBuilder(512);
        json.append('{');
        // 来源身份：DWD 需要它来记录 source_task_id / source_attempt_id。
        appendString(json, "task_id", rs.getString("task_id"));
        appendString(json, "attempt_id", rs.getString("attempt_id"));
        appendNumber(json, "fencing_token", rs.getLong("fencing_token"));
        appendNumber(json, "claim_generation", rs.getLong("claim_generation"));
        appendString(json, "callback_type", rs.getString("callback_type"));
        appendString(json, "order_id", rs.getString("order_id"));
        appendString(json, "source_app_id", rs.getString("source_app_id"));
        appendString(json, "poi_code", rs.getString("poi_code"));
        appendNullableString(json, "poi_name", rs.getString("poi_name"));
        appendString(json, "raw_status", rs.getString("raw_status"));
        appendString(json, "raw_pay_type", rs.getString("raw_pay_type"));
        appendString(json, "total_amount_yuan", rs.getString("total_amount_yuan"));
        appendString(json, "original_amount_yuan", rs.getString("original_amount_yuan"));
        appendString(json, "shipping_fee_yuan", rs.getString("shipping_fee_yuan"));
        appendNullableLong(json, "online_payment_cent", rs.getObject("online_payment_cent", Long.class));
        appendNullableLong(json, "poi_receive_cent", rs.getObject("poi_receive_cent", Long.class));
        appendNullableLong(json, "logistics_fee_cent", rs.getObject("logistics_fee_cent", Long.class));
        appendNullableLong(json, "platform_service_fee_cent",
                rs.getObject("platform_service_fee_cent", Long.class));
        appendNumber(json, "item_count", rs.getInt("item_count"));
        appendString(json, "order_created_at", rs.getString("order_created_at"));
        appendString(json, "source_event_at", rs.getString("source_event_at"));
        appendNullableString(json, "source_updated_at", rs.getString("source_updated_at"));
        appendString(json, "input_ref", rs.getString("input_ref"));
        appendString(json, "input_version", rs.getString("input_version"));
        appendString(json, "input_content_type", rs.getString("input_content_type"));
        // 最后一列：不加尾随逗号（前面每个 append 都会补 ','，因此这里单独处理）。
        json.append("\"raw_payload_sha256\":");
        String digest = rs.getString("raw_payload_sha256");
        if (digest == null) {
            json.append("null");
        } else {
            appendQuoted(json, digest);
        }
        json.append('}');
        return json.toString();
    }

    private static String toFuiouPaymentJson(java.sql.ResultSet rs) throws java.sql.SQLException {
        StringBuilder json = new StringBuilder(512);
        json.append('{');
        appendString(json, "task_id", rs.getString("task_id"));
        appendString(json, "attempt_id", rs.getString("attempt_id"));
        appendNumber(json, "fencing_token", rs.getLong("fencing_token"));
        appendNumber(json, "claim_generation", rs.getLong("claim_generation"));
        appendString(json, "pay_ssn", rs.getString("pay_ssn"));
        appendString(json, "pay_tm", rs.getString("pay_tm"));
        appendString(json, "mchnt_cd", rs.getString("mchnt_cd"));
        appendString(json, "pay_state", rs.getString("pay_state"));
        appendNullableString(json, "source_pay_ssn", rs.getString("source_pay_ssn"));
        appendNullableString(json, "refund_tm", rs.getString("refund_tm"));
        appendNullableString(json, "refund_amt", rs.getString("refund_amt"));
        appendString(json, "fy_settle", rs.getString("fy_settle"));
        appendString(json, "acnt_no_info_list", rs.getString("acnt_no_info_list"));
        appendString(json, "pay_amt", rs.getString("pay_amt"));
        appendString(json, "order_no", rs.getString("order_no"));
        appendString(json, "raw_json", rs.getString("raw_json"));
        appendString(json, "input_ref", rs.getString("input_ref"));
        appendString(json, "input_version", rs.getString("input_version"));
        appendString(json, "input_content_type", rs.getString("input_content_type"));
        json.append("\"raw_payload_sha256\":");
        String digest = rs.getString("raw_payload_sha256");
        if (digest == null) {
            json.append("null");
        } else {
            appendQuoted(json, digest);
        }
        json.append('}');
        return json.toString();
    }

    private static void appendString(StringBuilder json, String name, String value) {
        json.append('"').append(name).append("\":");
        if (value == null) {
            json.append("null");
        } else {
            escape(json, value);
        }
        json.append(',');
    }

    private static void appendNullableString(StringBuilder json, String name, String value) {
        appendString(json, name, value);
    }

    private static void appendNullableLong(StringBuilder json, String name, Long value) {
        json.append('"').append(name).append("\":");
        // NULL 必须写成 JSON null：写成 0 会把「来源未提供」伪装成「来源给了 0」。
        json.append(value == null ? "null" : value.toString()).append(',');
    }

    private static void appendNumber(StringBuilder json, String name, int value) {
        json.append('"').append(name).append("\":").append(value).append(',');
    }

    private static void appendNumber(StringBuilder json, String name, long value) {
        json.append('"').append(name).append("\":").append(value).append(',');
    }

    private static void escape(StringBuilder json, String value) {
        appendQuoted(json, value);
    }

    /** 追加一个带引号的 JSON 字符串值（不含字段名）。 */
    private static void appendQuoted(StringBuilder json, String value) {
        json.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        json.append(String.format("\\u%04x", (int) ch));
                    } else {
                        json.append(ch);
                    }
                }
            }
        }
        json.append('"');
    }

    static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA_256_UNAVAILABLE", exception);
        }
    }

    /** 一次成功读取的结果：规范化 JSON 与内容摘要。 */
    public record ReadResult(String json, String sha256) {
    }

    /** 该 Claim 身份在 ODS 中不存在。 */
    public static class OdsRowNotFoundException extends RuntimeException {
        public OdsRowNotFoundException(String reference) {
            super("ODS_ROW_NOT_FOUND:" + reference);
        }
    }

    /** 同一 Claim 身份命中多行，属数据异常。 */
    public static class OdsRowAmbiguousException extends RuntimeException {
        public OdsRowAmbiguousException(String reference, int rows) {
            super("ODS_ROW_AMBIGUOUS:" + reference + ":rows=" + rows);
        }
    }
}
