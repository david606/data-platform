package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link OdsRowReader} 列集下沉后的契约：JSON 字节、SHA-256、行数与未知表。
 *
 * <p>不连接 Doris。JDBC 用 mock；JSON 黄金样例锁定既有手写序列化。</p>
 */
class OdsRowReaderTest {

    private static final String MEITUAN_REF =
            "ods-row://ods_meituan_order/source-task-1/source-attempt-1/1/1";
    private static final String FUIOU_REF =
            "ods-row://ods_fuiou_payment_push/pay-task-1/pay-attempt-1/2/3";
    private static final String UNKNOWN_REF =
            "ods-row://ods_unknown_table/task-1/attempt-1/1/1";

    private static final String MEITUAN_GOLDEN_JSON =
            "{\"task_id\":\"source-task-1\",\"attempt_id\":\"source-attempt-1\","
                    + "\"fencing_token\":1,\"claim_generation\":1,"
                    + "\"callback_type\":\"441\",\"order_id\":\"ORDER-1\","
                    + "\"source_app_id\":\"10001\",\"poi_code\":\"2000001\","
                    + "\"poi_name\":\"店名 \\\"A\\\"\\\\\","
                    + "\"raw_status\":\"4\",\"raw_pay_type\":\"2\","
                    + "\"total_amount_yuan\":\"123.45\",\"original_amount_yuan\":\"150.00\","
                    + "\"shipping_fee_yuan\":\"5.50\","
                    + "\"online_payment_cent\":12345,\"poi_receive_cent\":null,"
                    + "\"logistics_fee_cent\":null,\"platform_service_fee_cent\":null,"
                    + "\"item_count\":5,"
                    + "\"order_created_at\":\"2026-12-23T03:26:21Z\","
                    + "\"source_event_at\":\"2026-12-23T03:28:21Z\","
                    + "\"source_updated_at\":null,"
                    + "\"input_ref\":\"ingestion-record/e078d511-05a2-47ea-bdc6-1e2e049dbbdc/raw-payload\","
                    + "\"input_version\":\"v1\",\"input_content_type\":\"application/json\","
                    + "\"raw_payload_sha256\":\"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc\"}";

    private static final String FUIOU_GOLDEN_JSON =
            "{\"task_id\":\"pay-task-1\",\"attempt_id\":\"pay-attempt-1\","
                    + "\"fencing_token\":2,\"claim_generation\":3,"
                    + "\"pay_ssn\":\"SSN-1\",\"pay_tm\":\"20261230120000\",\"mchnt_cd\":\"0002900F0041072\","
                    + "\"pay_state\":\"1\",\"source_pay_ssn\":null,\"refund_tm\":null,\"refund_amt\":null,"
                    + "\"fy_settle\":\"1\",\"acnt_no_info_list\":\"[]\",\"pay_amt\":\"1.00\","
                    + "\"order_no\":\"ORDER-PAY-1\","
                    + "\"raw_json\":\"{\\\"k\\\":\\\"v\\\\n\\\"}\","
                    + "\"input_ref\":\"ingestion-record/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/raw-payload\","
                    + "\"input_version\":\"v1\",\"input_content_type\":\"application/json\","
                    + "\"raw_payload_sha256\":\"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd\"}";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OdsRowReader reader = new OdsRowReader(jdbc, List.of(
            new MeituanOrderOdsRowSource(), new FuiouPaymentOdsRowSource()));

    @Test
    void meituanOrderJsonAndSha256MatchGoldenSample() throws Exception {
        stubQuery(MeituanOrderOdsRowSource.SELECT_SQL, meituanResultSet());

        OdsRowReader.ReadResult result = reader.readOne(parse(MEITUAN_REF));

        assertThat(result.json()).isEqualTo(MEITUAN_GOLDEN_JSON);
        assertThat(result.sha256()).isEqualTo(sha256(MEITUAN_GOLDEN_JSON));
        verify(jdbc).query(eq(MeituanOrderOdsRowSource.SELECT_SQL), any(RowMapper.class),
                eq("source-task-1"), eq("source-attempt-1"), eq(1L), eq(1L));
    }

    @Test
    void fuiouPaymentJsonAndSha256MatchGoldenSample() throws Exception {
        stubQuery(FuiouPaymentOdsRowSource.SELECT_SQL, fuiouResultSet());

        OdsRowReader.ReadResult result = reader.readOne(parse(FUIOU_REF));

        assertThat(result.json()).isEqualTo(FUIOU_GOLDEN_JSON);
        assertThat(result.sha256()).isEqualTo(sha256(FUIOU_GOLDEN_JSON));
        verify(jdbc).query(eq(FuiouPaymentOdsRowSource.SELECT_SQL), any(RowMapper.class),
                eq("pay-task-1"), eq("pay-attempt-1"), eq(2L), eq(3L));
    }

    @Test
    void zeroRowsThrowsNotFound() {
        when(jdbc.query(eq(MeituanOrderOdsRowSource.SELECT_SQL), any(RowMapper.class),
                any(), any(), any(), any())).thenReturn(List.of());

        assertThatThrownBy(() -> reader.readOne(parse(MEITUAN_REF)))
                .isInstanceOf(OdsRowReader.OdsRowNotFoundException.class)
                .hasMessage("ODS_ROW_NOT_FOUND:" + MEITUAN_REF);
    }

    @Test
    void multipleRowsThrowsAmbiguous() throws Exception {
        ResultSet first = meituanResultSet();
        ResultSet second = meituanResultSet();
        when(jdbc.query(eq(MeituanOrderOdsRowSource.SELECT_SQL), any(RowMapper.class),
                any(), any(), any(), any())).thenAnswer(invocation -> {
            RowMapper<String> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(first, 0), mapper.mapRow(second, 1));
        });

        assertThatThrownBy(() -> reader.readOne(parse(MEITUAN_REF)))
                .isInstanceOf(OdsRowReader.OdsRowAmbiguousException.class)
                .hasMessage("ODS_ROW_AMBIGUOUS:" + MEITUAN_REF + ":rows=2");
    }

    @Test
    void unknownTableDoesNotQueryJdbc() {
        assertThatThrownBy(() -> reader.readOne(parse(UNKNOWN_REF)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_TABLE_UNSUPPORTED:ods_unknown_table");
        verifyNoInteractions(jdbc);
    }

    @Test
    void duplicateSourceTableFailsAtConstruction() {
        OdsRowTableSource first = new MeituanOrderOdsRowSource();
        OdsRowTableSource duplicate = new OdsRowTableSource() {
            @Override
            public String table() {
                return first.table();
            }

            @Override
            public String selectSql() {
                return first.selectSql();
            }

            @Override
            public String toJson(ResultSet resultSet) {
                throw new UnsupportedOperationException();
            }
        };

        assertThatThrownBy(() -> new OdsRowReader(jdbc, List.of(first, duplicate)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_ODS_ROW_TABLE_SOURCE:ods_meituan_order");
        verify(jdbc, never()).query(any(), any(RowMapper.class), any(), any(), any(), any());
    }

    @Test
    void databaseFailurePropagatesWithoutWrapping() {
        DataAccessResourceFailureException failure =
                new DataAccessResourceFailureException("doris unavailable");
        when(jdbc.query(eq(MeituanOrderOdsRowSource.SELECT_SQL), any(RowMapper.class),
                any(), any(), any(), any())).thenThrow(failure);

        assertThatThrownBy(() -> reader.readOne(parse(MEITUAN_REF)))
                .isSameAs(failure);
    }

    private void stubQuery(String sql, ResultSet resultSet) {
        when(jdbc.query(eq(sql), any(RowMapper.class), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    RowMapper<String> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(resultSet, 0));
                });
    }

    private static OdsRowReference parse(String ref) {
        return OdsRowReference.parse(ref, Set.of(
                "ods_meituan_order", "ods_fuiou_payment_push", "ods_unknown_table"));
    }

    private static ResultSet meituanResultSet() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("task_id")).thenReturn("source-task-1");
        when(rs.getString("attempt_id")).thenReturn("source-attempt-1");
        when(rs.getLong("fencing_token")).thenReturn(1L);
        when(rs.getLong("claim_generation")).thenReturn(1L);
        when(rs.getString("callback_type")).thenReturn("441");
        when(rs.getString("order_id")).thenReturn("ORDER-1");
        when(rs.getString("source_app_id")).thenReturn("10001");
        when(rs.getString("poi_code")).thenReturn("2000001");
        when(rs.getString("poi_name")).thenReturn("店名 \"A\"\\");
        when(rs.getString("raw_status")).thenReturn("4");
        when(rs.getString("raw_pay_type")).thenReturn("2");
        when(rs.getString("total_amount_yuan")).thenReturn("123.45");
        when(rs.getString("original_amount_yuan")).thenReturn("150.00");
        when(rs.getString("shipping_fee_yuan")).thenReturn("5.50");
        when(rs.getObject("online_payment_cent", Long.class)).thenReturn(12345L);
        when(rs.getObject("poi_receive_cent", Long.class)).thenReturn(null);
        when(rs.getObject("logistics_fee_cent", Long.class)).thenReturn(null);
        when(rs.getObject("platform_service_fee_cent", Long.class)).thenReturn(null);
        when(rs.getInt("item_count")).thenReturn(5);
        when(rs.getString("order_created_at")).thenReturn("2026-12-23T03:26:21Z");
        when(rs.getString("source_event_at")).thenReturn("2026-12-23T03:28:21Z");
        when(rs.getString("source_updated_at")).thenReturn(null);
        when(rs.getString("input_ref"))
                .thenReturn("ingestion-record/e078d511-05a2-47ea-bdc6-1e2e049dbbdc/raw-payload");
        when(rs.getString("input_version")).thenReturn("v1");
        when(rs.getString("input_content_type")).thenReturn("application/json");
        when(rs.getString("raw_payload_sha256"))
                .thenReturn("cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc");
        return rs;
    }

    private static ResultSet fuiouResultSet() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("task_id")).thenReturn("pay-task-1");
        when(rs.getString("attempt_id")).thenReturn("pay-attempt-1");
        when(rs.getLong("fencing_token")).thenReturn(2L);
        when(rs.getLong("claim_generation")).thenReturn(3L);
        when(rs.getString("pay_ssn")).thenReturn("SSN-1");
        when(rs.getString("pay_tm")).thenReturn("20261230120000");
        when(rs.getString("mchnt_cd")).thenReturn("0002900F0041072");
        when(rs.getString("pay_state")).thenReturn("1");
        when(rs.getString("source_pay_ssn")).thenReturn(null);
        when(rs.getString("refund_tm")).thenReturn(null);
        when(rs.getString("refund_amt")).thenReturn(null);
        when(rs.getString("fy_settle")).thenReturn("1");
        when(rs.getString("acnt_no_info_list")).thenReturn("[]");
        when(rs.getString("pay_amt")).thenReturn("1.00");
        when(rs.getString("order_no")).thenReturn("ORDER-PAY-1");
        when(rs.getString("raw_json")).thenReturn("{\"k\":\"v\\n\"}");
        when(rs.getString("input_ref"))
                .thenReturn("ingestion-record/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/raw-payload");
        when(rs.getString("input_version")).thenReturn("v1");
        when(rs.getString("input_content_type")).thenReturn("application/json");
        when(rs.getString("raw_payload_sha256"))
                .thenReturn("dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd");
        return rs;
    }

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
    }
}
