package com.mtx.dataplatform.workerruntime.execution.fuiou;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushReadModel;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 只读已发布富友订单推送 ODS。不扫描未发布物理行，不只读取当前 Pointer。
 */
public class PublishedFuiouOrderLookup {

    private static final Logger log = LoggerFactory.getLogger(PublishedFuiouOrderLookup.class);

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_no, order_type, push_type, rec_upd_tm, mchnt_cd,
                   shop_id, order_state, order_amt, pay_amt, crt_tm, channel_type, pay_ssn,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_fuiou_order_push
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private static final String DATABASE = "data_platform_poc";
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");

    private final JdbcTemplate jdbc;
    private final PublishedDatasetVersionClient publishedClient;

    public PublishedFuiouOrderLookup(DataSource dataSource, PublishedDatasetVersionClient publishedClient) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), publishedClient);
    }

    PublishedFuiouOrderLookup(JdbcTemplate jdbc, PublishedDatasetVersionClient publishedClient) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.publishedClient = Objects.requireNonNull(publishedClient, "publishedClient");
    }

    public PublishedRow<OdsFuiouOrderPushRow> requirePublishedOrder(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new LookupException("FUIOU_DWD_ORDER_NO_REQUIRED");
        }
        final List<String> versionIds;
        try {
            versionIds = publishedClient.listPublishedVersionIds(OdsFuiouOrderPushReadModel.DATASET_ID);
        } catch (RuntimeException exception) {
            throw new LookupException("FUIOU_DWD_PUBLICATION_UNAVAILABLE", exception);
        }
        PublishedRow<OdsFuiouOrderPushRow> found = null;
        for (String versionId : versionIds) {
            Optional<PublishedRow<OdsFuiouOrderPushRow>> matchInVersion = findInVersion(versionId, orderNo);
            if (matchInVersion.isEmpty()) {
                continue;
            }
            PublishedRow<OdsFuiouOrderPushRow> candidate = matchInVersion.get();
            if (found == null) {
                found = candidate;
                continue;
            }
            if (!found.contentDigest().equals(candidate.contentDigest())) {
                throw new LookupException("FUIOU_DWD_ORDER_AMBIGUOUS");
            }
        }
        if (found == null) {
            throw new LookupException("FUIOU_DWD_ORDER_NOT_PUBLISHED");
        }
        return found;
    }

    private Optional<PublishedRow<OdsFuiouOrderPushRow>> findInVersion(String versionId, String orderNo) {
        PublishedDatasetSnapshot snapshot;
        try {
            snapshot = publishedClient.findPublished(OdsFuiouOrderPushReadModel.DATASET_ID, versionId).orElse(null);
        } catch (RuntimeException exception) {
            throw new LookupException("FUIOU_DWD_VERSION_REJECTED", exception);
        }
        if (snapshot == null) {
            return Optional.empty();
        }
        PublishedRow<OdsFuiouOrderPushRow> matchRow = null;
        for (PublishedDatasetSnapshot.Member member : snapshot.members()) {
            if (!OdsFuiouOrderPushRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
                log.info("Skip ODS member with unreadable schema: versionId={}, objectKey={}, schemaDigest={}",
                        versionId, member.objectKey(), member.schemaDigest());
                continue;
            }
            OdsFuiouOrderPushRow row = read(member);
            if (!orderNo.equals(row.orderNo())) {
                continue;
            }
            if (matchRow != null) {
                throw new LookupException("FUIOU_DWD_PUBLISHED_MEMBER_AMBIGUOUS");
            }
            matchRow = new PublishedRow<>(versionId, row, row.contentDigest());
        }
        return Optional.ofNullable(matchRow);
    }

    private OdsFuiouOrderPushRow read(PublishedDatasetSnapshot.Member member) {
        Locator locator = parseLocator(member);
        List<OdsFuiouOrderPushRow> rows = jdbc.query(SELECT_SQL, rowMapper(),
                locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        if (rows.size() != 1) {
            throw new LookupException("FUIOU_DWD_ORDER_CLAIM_NOT_FOUND");
        }
        OdsFuiouOrderPushRow row = rows.getFirst();
        if (member.contentDigest() == null || !row.contentDigest().equalsIgnoreCase(member.contentDigest())) {
            throw new LookupException("FUIOU_DWD_ORDER_CONTENT_DIGEST_MISMATCH");
        }
        return row;
    }

    private Locator parseLocator(PublishedDatasetSnapshot.Member member) {
        if (!"DORIS".equals(member.storageEngine())
                || !OdsFuiouOrderPushRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw new LookupException("FUIOU_DWD_ORDER_STORAGE_PROFILE_MISMATCH");
        }
        if (!OdsFuiouOrderPushRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw new LookupException("FUIOU_DWD_ORDER_SCHEMA_DIGEST_MISMATCH");
        }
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
            if (segments.length != 5 || !OdsFuiouOrderPushRow.TABLE.equals(segments[0])) {
                throw new IllegalArgumentException("locator table");
            }
            return new Locator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw new LookupException("FUIOU_DWD_ORDER_PHYSICAL_LOCATOR_INVALID", exception);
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

    private static RowMapper<OdsFuiouOrderPushRow> rowMapper() {
        return (rs, rowNum) -> new OdsFuiouOrderPushRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_no"), rs.getString("order_type"),
                rs.getString("push_type"), rs.getString("rec_upd_tm"),
                rs.getString("mchnt_cd"), rs.getString("shop_id"),
                rs.getString("order_state"), rs.getString("order_amt"),
                rs.getString("pay_amt"), rs.getString("crt_tm"),
                rs.getString("channel_type"), rs.getString("pay_ssn"),
                rs.getString("input_ref"), rs.getString("input_version"),
                rs.getString("input_content_type"), rs.getString("raw_payload_sha256"));
    }

    private record Locator(String taskId, String attemptId, long fencingToken, long claimGeneration) {
    }

    public record PublishedRow<T>(String datasetVersionId, T row, String contentDigest) {
        public PublishedRow {
            Objects.requireNonNull(datasetVersionId, "datasetVersionId");
            Objects.requireNonNull(row, "row");
            Objects.requireNonNull(contentDigest, "contentDigest");
        }
    }

    public static class LookupException extends RuntimeException {
        public LookupException(String message) {
            super(message);
        }

        public LookupException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
