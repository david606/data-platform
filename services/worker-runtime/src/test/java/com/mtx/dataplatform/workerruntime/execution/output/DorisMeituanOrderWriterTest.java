package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证美团订单物理写入端口的 SQL 口径与 NULL 读写。
 *
 * <p>Mock JDBC，不连接 Doris。重点验证两件容易出错的事：</p>
 * <ol>
 *   <li>可空列必须用 {@code getObject(..., Long.class)} 读取：{@code getLong} 会把 NULL 读成 0；</li>
 *   <li>写入参数顺序必须与 DDL 列顺序一致，否则列错位但不会报错。</li>
 * </ol>
 */
class DorisMeituanOrderWriterTest {

    private static final String DIGEST = "a".repeat(64);

    @SuppressWarnings("unchecked")
    private static RowMapper<OdsMeituanOrderRow> anyRowMapper() {
        return any(RowMapper.class);
    }

    private static OdsMeituanOrderRow row(Long onlinePaymentCent) {
        return new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                onlinePaymentCent, 1299L, 370L, 456L, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", "2026-12-06T06:43:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void insertsAllColumnsInDeclaredOrder() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(eq(DorisMeituanOrderWriter.INSERT_SQL), any(Object[].class))).thenReturn(1);

        new DorisMeituanOrderWriter(jdbc).write(row(1725L));

        verify(jdbc).update(DorisMeituanOrderWriter.INSERT_SQL,
                "task-1", "attempt-1", 7L, 3L,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                1725L, 1299L, 370L, 456L, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", "2026-12-06T06:43:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void writesNullForMissingCentInsteadOfZero() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(eq(DorisMeituanOrderWriter.INSERT_SQL), any(Object[].class))).thenReturn(1);

        new DorisMeituanOrderWriter(jdbc).write(row(null));

        verify(jdbc).update(DorisMeituanOrderWriter.INSERT_SQL,
                "task-1", "attempt-1", 7L, 3L,
                "441", "9000000000000000001", "10001", "2000001", "示例门店",
                "2", "2", "17.25", "33.45", "3.70",
                // 第 15 个参数必须是 null，不是 0。
                (Object) null, 1299L, 370L, 456L, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", "2026-12-06T06:43:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
    }

    @Test
    void readsBackUsingAllFourClaimIdentityFields() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisMeituanOrderWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L))).thenReturn(List.of(row(1725L)));

        DorisMeituanOrderWriter.ReadResult result =
                new DorisMeituanOrderWriter(jdbc).read("task-1", "attempt-1", 7, 3);

        assertThat(result.present()).isTrue();
        assertThat(result.row()).isEqualTo(row(1725L));
    }

    @Test
    void readsNullableCentAsNullRatherThanZero() throws SQLException {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getString("task_id")).thenReturn("task-1");
        when(resultSet.getString("attempt_id")).thenReturn("attempt-1");
        when(resultSet.getLong("fencing_token")).thenReturn(7L);
        when(resultSet.getLong("claim_generation")).thenReturn(3L);
        when(resultSet.getString("callback_type")).thenReturn("441");
        when(resultSet.getString("order_id")).thenReturn("9000000000000000001");
        when(resultSet.getString("source_app_id")).thenReturn("10001");
        when(resultSet.getString("poi_code")).thenReturn("2000001");
        when(resultSet.getString("poi_name")).thenReturn(null);
        when(resultSet.getString("raw_status")).thenReturn("2");
        when(resultSet.getString("raw_pay_type")).thenReturn("2");
        when(resultSet.getString("total_amount_yuan")).thenReturn("17.25");
        when(resultSet.getString("original_amount_yuan")).thenReturn("33.45");
        when(resultSet.getString("shipping_fee_yuan")).thenReturn("3.70");
        when(resultSet.getObject("online_payment_cent", Long.class)).thenReturn(null);
        when(resultSet.getObject("poi_receive_cent", Long.class)).thenReturn(1299L);
        when(resultSet.getObject("logistics_fee_cent", Long.class)).thenReturn(370L);
        when(resultSet.getObject("platform_service_fee_cent", Long.class)).thenReturn(456L);
        when(resultSet.getInt("item_count")).thenReturn(4);
        when(resultSet.getString("order_created_at")).thenReturn("2026-12-06T06:43:23Z");
        when(resultSet.getString("source_event_at")).thenReturn("2026-12-06T06:43:35Z");
        when(resultSet.getString("source_updated_at")).thenReturn("2026-12-06T06:43:31Z");
        when(resultSet.getString("input_ref")).thenReturn("ingestion-record/1/raw-payload");
        when(resultSet.getString("input_version")).thenReturn("v1");
        when(resultSet.getString("input_content_type")).thenReturn("application/json");
        when(resultSet.getString("raw_payload_sha256")).thenReturn(DIGEST);

        when(jdbc.query(eq(DorisMeituanOrderWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(resultSet, 0));
                });

        DorisMeituanOrderWriter.ReadResult result =
                new DorisMeituanOrderWriter(jdbc).read("task-1", "attempt-1", 7, 3);

        // 读回 NULL 必须仍是 null；若用 getLong 会得到 0，等于伪造金额。
        assertThat(result.row().onlinePaymentCent()).isNull();
        assertThat(result.row().poiName()).isNull();
        assertThat(result.row().poiReceiveCent()).isEqualTo(1299L);
        // 读回的行必须能重算出与写入端一致的摘要（此处 poi_name 也为 NULL）。
        OdsMeituanOrderRow expected = new OdsMeituanOrderRow(
                "task-1", "attempt-1", 7, 3,
                "441", "9000000000000000001", "10001", "2000001", null,
                "2", "2", "17.25", "33.45", "3.70",
                null, 1299L, 370L, 456L, 4,
                "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", "2026-12-06T06:43:31Z",
                "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);
        assertThat(result.row().contentDigest()).isEqualTo(expected.contentDigest());
    }

    @Test
    void rejectsAmbiguousReadBackInsteadOfSelectingAnArbitraryRow() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisMeituanOrderWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L)))
                .thenReturn(List.of(row(1725L), row(1725L)));

        assertThatThrownBy(() -> new DorisMeituanOrderWriter(jdbc).read("task-1", "attempt-1", 7, 3))
                .isInstanceOf(DorisMeituanOrderWriter.AmbiguousOdsMeituanOrderException.class)
                .hasMessage("DORIS_ODS_MEITUAN_ORDER_RESULT_AMBIGUOUS");
    }

    @Test
    void targetsOnlyItsOwnTable() {
        // 隔离性：SQL 只能指向 ods_meituan_order，不得读写两条 POC 表。
        assertThat(DorisMeituanOrderWriter.INSERT_SQL).contains("data_platform_poc.ods_meituan_order");
        assertThat(DorisMeituanOrderWriter.SELECT_SQL).contains("data_platform_poc.ods_meituan_order");
        assertThat(DorisMeituanOrderWriter.INSERT_SQL).doesNotContain("ods_order_poc");
        assertThat(DorisMeituanOrderWriter.SELECT_SQL).doesNotContain("ods_payment_poc");
    }
}
