package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DorisPhysicalOutputVerifierOdsOrderTest {

    private static final String TASK_ID = "task-1";
    private static final String ATTEMPT_ID = "attempt-1";
    private static final long FENCING_TOKEN = 7L;
    private static final long CLAIM_GENERATION = 3L;
    private static final String LOCATOR =
            "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/3";

    @Test
    void verifiesSchemaSingleRowAndCanonicalContentEvidence() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsOrderPocRow row = row();
        stubSchema(jdbc, false);
        when(jdbc.query(eq(DorisPhysicalOutputVerifier.ODS_SELECT_SQL), anyOdsRowMapper(),
                eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                new DorisPhysicalOutputVerifier(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedSchemaDigest()).isEqualTo(OdsOrderPocRow.schemaDigest());
        assertThat(result.observedContentDigest()).isEqualTo(row.contentDigest());
        assertThat(result.observedObjectVersion()).isEqualTo("sha256:" + row.contentDigest());
        assertThat(result.observedRowCount()).isEqualTo(1L);
        assertThat(result.observedByteSize()).isEqualTo((long) row.canonicalBytes().length);
    }

    @Test
    void rejectsAnUnexpectedPhysicalSchema() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OdsOrderPocRow row = row();
        stubSchema(jdbc, true);
        when(jdbc.query(eq(DorisPhysicalOutputVerifier.ODS_SELECT_SQL), anyOdsRowMapper(),
                eq(TASK_ID), eq(ATTEMPT_ID), eq(FENCING_TOKEN), eq(CLAIM_GENERATION)))
                .thenReturn(List.of(row));

        PhysicalOutputVerifier.VerificationResult result =
                new DorisPhysicalOutputVerifier(jdbc).verify(request(row));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("DORIS_ODS_ORDER_SCHEMA_MISMATCH");
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<OdsOrderPocRow> anyOdsRowMapper() {
        return any(RowMapper.class);
    }

    private static OdsOrderPocRow row() {
        return new OdsOrderPocRow(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "ORDER-1", "ingestion/record-1", "v1", "application/json", "a".repeat(64));
    }

    private static PhysicalOutputVerifier.VerificationRequest request(OdsOrderPocRow row) {
        OutputManifest.Member member = new OutputManifest.Member(
                OdsOrderPocRow.TABLE,
                OdsOrderPocRow.LOGICAL_OBJECT_ID,
                OutputManifest.ObjectKind.OBJECT,
                LOCATOR,
                "sha256:" + row.contentDigest(),
                OdsOrderPocRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                OdsOrderPocRow.STORAGE_PROFILE_ID);
        return new PhysicalOutputVerifier.VerificationRequest(
                TASK_ID, ATTEMPT_ID, FENCING_TOKEN, CLAIM_GENERATION,
                "manifest-ods-1", "b".repeat(64), member);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void stubSchema(JdbcTemplate jdbc, boolean mismatch) throws Exception {
        List<Map<String, String>> columns = new ArrayList<>();
        add(columns, "task_id", mismatch ? "varchar(64)" : "varchar(128)", true);
        add(columns, "attempt_id", "varchar(128)", true);
        add(columns, "fencing_token", "bigint", true);
        add(columns, "claim_generation", "bigint", true);
        add(columns, "order_id", "varchar(128)", false);
        add(columns, "input_ref", "varchar(512)", false);
        add(columns, "input_version", "varchar(256)", false);
        add(columns, "input_content_type", "varchar(128)", false);
        add(columns, "raw_payload_sha256", "char(64)", false);

        when(jdbc.query(eq(DorisPhysicalOutputVerifier.ODS_DESCRIBE_SQL), any(RowMapper.class)))
                .thenAnswer(invocation -> {
                    RowMapper mapper = invocation.getArgument(1);
                    List<Object> mapped = new ArrayList<>();
                    int index = 0;
                    for (Map<String, String> column : columns) {
                        ResultSet rs = mock(ResultSet.class);
                        when(rs.getString("Field")).thenReturn(column.get("Field"));
                        when(rs.getString("Type")).thenReturn(column.get("Type"));
                        when(rs.getString("Null")).thenReturn("false");
                        when(rs.getString("Key")).thenReturn(column.get("Key"));
                        mapped.add(mapper.mapRow(rs, index++));
                    }
                    return mapped;
                });
    }

    private static void add(List<Map<String, String>> columns, String name, String type, boolean key) {
        Map<String, String> column = new LinkedHashMap<>();
        column.put("Field", name);
        column.put("Type", type);
        column.put("Key", Boolean.toString(key));
        columns.add(column);
    }
}
