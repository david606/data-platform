package com.mtx.dataplatform.workerruntime.execution.fuiou;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushReadModel;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 在已发布的富友支付 ODS 历史版本中查找 {@code payState=1} 的原支付观察。
 *
 * <p>不扫描未发布物理行，不使用当前 Pointer 作为唯一可见性。复用控制面版本列表 +
 * Manifest 成员 Claim 读取（与 ADS 相同边界）。</p>
 */
public class PublishedFuiouPaymentLookup {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                   fy_settle, acnt_no_info_list, pay_amt, order_no, raw_json,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_fuiou_payment_push
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private static final String DATABASE = "data_platform_poc";
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");

    private final JdbcTemplate jdbc;
    private final PublishedDatasetVersionClient publishedClient;

    public PublishedFuiouPaymentLookup(DataSource dataSource, PublishedDatasetVersionClient publishedClient) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), publishedClient);
    }

    PublishedFuiouPaymentLookup(JdbcTemplate jdbc, PublishedDatasetVersionClient publishedClient) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.publishedClient = Objects.requireNonNull(publishedClient, "publishedClient");
    }

    public OriginalPayment requirePublishedPayment(String paySsn) {
        if (paySsn == null || paySsn.isBlank()) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_SSN_MISSING");
        }
        final List<String> versionIds;
        try {
            versionIds = publishedClient.listPublishedVersionIds(OdsFuiouPaymentPushReadModel.DATASET_ID);
        } catch (RuntimeException exception) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_PUBLICATION_UNAVAILABLE", exception);
        }
        OriginalPayment found = null;
        for (String versionId : versionIds) {
            Optional<OriginalPayment> match = findInVersion(versionId, paySsn);
            if (match.isEmpty()) {
                continue;
            }
            OriginalPayment candidate = match.get();
            if (found == null) {
                found = candidate;
                continue;
            }
            if (!found.row().contentDigest().equals(candidate.row().contentDigest())) {
                throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_AMBIGUOUS");
            }
        }
        if (found == null) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_NOT_PUBLISHED");
        }
        return found;
    }

    private Optional<OriginalPayment> findInVersion(String versionId, String paySsn) {
        PublishedDatasetSnapshot snapshot;
        try {
            snapshot = publishedClient.findPublished(OdsFuiouPaymentPushReadModel.DATASET_ID, versionId)
                    .orElse(null);
        } catch (RuntimeException exception) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_VERSION_REJECTED", exception);
        }
        if (snapshot == null) {
            return Optional.empty();
        }
        OriginalPayment match = null;
        for (PublishedDatasetSnapshot.Member member : snapshot.members()) {
            OdsFuiouPaymentPushRow row = readMember(member);
            if (!paySsn.equals(row.paySsn())) {
                continue;
            }
            if (!"1".equals(row.payState())) {
                throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_NOT_PAYMENT_STATE");
            }
            if (match != null) {
                throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_AMBIGUOUS");
            }
            match = new OriginalPayment(versionId, row);
        }
        return Optional.ofNullable(match);
    }

    private OdsFuiouPaymentPushRow readMember(PublishedDatasetSnapshot.Member member) {
        if (!"DORIS".equals(member.storageEngine())
                || !OdsFuiouPaymentPushRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_STORAGE_PROFILE_MISMATCH");
        }
        if (!OdsFuiouPaymentPushRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_SCHEMA_DIGEST_MISMATCH");
        }
        Locator locator = parseLocator(member);
        List<OdsFuiouPaymentPushRow> rows = jdbc.query(SELECT_SQL, rowMapper(),
                locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        if (rows.size() != 1) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_CLAIM_NOT_FOUND");
        }
        OdsFuiouPaymentPushRow row = rows.getFirst();
        if (member.contentDigest() == null
                || !row.contentDigest().equalsIgnoreCase(member.contentDigest())) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_CONTENT_DIGEST_MISMATCH");
        }
        return row;
    }

    private static Locator parseLocator(PublishedDatasetSnapshot.Member member) {
        try {
            URI uri = URI.create(member.physicalLocator());
            if (!"doris".equals(uri.getScheme())
                    || !DATABASE.equals(uri.getRawAuthority())
                    || uri.getRawUserInfo() != null
                    || uri.getPort() != -1
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("locator authority");
            }
            String path = uri.getRawPath();
            if (path == null || !path.startsWith("/") || path.endsWith("/") || path.contains("%")) {
                throw new IllegalArgumentException("locator path");
            }
            String[] segments = path.substring(1).split("/", -1);
            if (segments.length != 5 || !OdsFuiouPaymentPushRow.TABLE.equals(segments[0])) {
                throw new IllegalArgumentException("locator table");
            }
            return new Locator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw new OriginalPaymentLookupException("FUIOU_ORIGINAL_PAYMENT_PHYSICAL_LOCATOR_INVALID", exception);
        }
    }

    private static String safeSegment(String value) {
        if (value == null || !SAFE_SEGMENT.matcher(value).matches()) {
            throw new IllegalArgumentException("Unsafe locator segment");
        }
        return value;
    }

    private static long positiveLong(String value) {
        if (value == null || !POSITIVE_INTEGER.matcher(value).matches()) {
            throw new IllegalArgumentException("Claim identity must be positive");
        }
        return Long.parseLong(value);
    }

    private static RowMapper<OdsFuiouPaymentPushRow> rowMapper() {
        return (rs, rowNum) -> new OdsFuiouPaymentPushRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("pay_ssn"),
                rs.getString("pay_tm"),
                rs.getString("mchnt_cd"),
                rs.getString("pay_state"),
                rs.getString("source_pay_ssn"),
                rs.getString("refund_tm"),
                rs.getString("refund_amt"),
                rs.getString("fy_settle"),
                rs.getString("acnt_no_info_list"),
                rs.getString("pay_amt"),
                rs.getString("order_no"),
                rs.getString("raw_json"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    public record OriginalPayment(String datasetVersionId, OdsFuiouPaymentPushRow row) {
        public OriginalPayment {
            Objects.requireNonNull(datasetVersionId, "datasetVersionId");
            Objects.requireNonNull(row, "row");
        }
    }

    private record Locator(String taskId, String attemptId, long fencingToken, long claimGeneration) {
    }

    public static class OriginalPaymentLookupException extends RuntimeException {
        public OriginalPaymentLookupException(String message) {
            super(message);
        }

        public OriginalPaymentLookupException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
