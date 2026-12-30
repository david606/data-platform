package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderReadModel;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryReadModel;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderReadModel;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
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
 * 只读已发布淘宝 217 ODS、getOrder ODS 与订单头 DWD。不扫描未发布物理行。
 */
public class PublishedTaobaoShangouOdsLookup {

    static final String SELECT_217_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, shop_id, request_id, source_event_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_taobao_shangou_order
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    static final String SELECT_DETAIL_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, trigger_source_event_id, trigger_request_id, source_app_id,
                   query_action, queried_at, query_http_status, query_response_json, query_response_sha256,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_taobao_order_detail_query
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    static final String SELECT_HEADER_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, shop_id, source_app_id, raw_order_status,
                   status_mapping_rule, status_mapping_evidence, total_price_cent,
                   amount_unit, amount_semantics, amount_evidence, join_rule,
                   source_217_dataset_version_id, source_217_task_id, source_217_attempt_id,
                   source_217_fencing_token, source_217_claim_generation, source_217_content_digest,
                   source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                   source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            FROM data_platform_poc.dwd_taobao_shangou_order_header
            WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
            """;

    private static final String DATABASE = "data_platform_poc";
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");

    private final JdbcTemplate jdbc;
    private final PublishedDatasetVersionClient publishedClient;

    public PublishedTaobaoShangouOdsLookup(DataSource dataSource, PublishedDatasetVersionClient publishedClient) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), publishedClient);
    }

    PublishedTaobaoShangouOdsLookup(JdbcTemplate jdbc, PublishedDatasetVersionClient publishedClient) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.publishedClient = Objects.requireNonNull(publishedClient, "publishedClient");
    }

    public PublishedRow<OdsTaobaoShangouOrderRow> requirePublished217(String orderId) {
        return requireOne(
                OdsTaobaoShangouOrderReadModel.DATASET_ID,
                orderId,
                this::read217,
                row -> "217".equals(row.callbackType()) && orderId.equals(row.orderId()),
                "TAOBAO_DWD_ORDER_ANCHOR_NOT_PUBLISHED",
                "TAOBAO_DWD_ORDER_ANCHOR_AMBIGUOUS",
                OdsTaobaoShangouOrderRow.TABLE,
                OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID,
                OdsTaobaoShangouOrderRow.schemaDigest());
    }

    public PublishedRow<OdsTaobaoOrderDetailQueryRow> requirePublishedGetOrder(String orderId) {
        return requireOne(
                OdsTaobaoOrderDetailQueryReadModel.DATASET_ID,
                orderId,
                this::readDetail,
                row -> OdsTaobaoOrderDetailQueryRow.QUERY_ACTION_GET_ORDER.equals(row.queryAction())
                        && orderId.equals(row.orderId()),
                "TAOBAO_DWD_ORDER_DETAIL_NOT_PUBLISHED",
                "TAOBAO_DWD_ORDER_DETAIL_AMBIGUOUS",
                OdsTaobaoOrderDetailQueryRow.TABLE,
                OdsTaobaoOrderDetailQueryRow.STORAGE_PROFILE_ID,
                OdsTaobaoOrderDetailQueryRow.schemaDigest());
    }

    public PublishedRow<DwdTaobaoShangouOrderHeaderRow> requirePublishedHeader(String orderId) {
        return requireOne(
                DwdTaobaoShangouOrderHeaderReadModel.DATASET_ID,
                orderId,
                this::readHeader,
                row -> orderId.equals(row.orderId()),
                "TAOBAO_DWD_ORDER_HEADER_NOT_PUBLISHED",
                "TAOBAO_DWD_ORDER_HEADER_AMBIGUOUS",
                DwdTaobaoShangouOrderHeaderRow.TABLE,
                DwdTaobaoShangouOrderHeaderRow.STORAGE_PROFILE_ID,
                DwdTaobaoShangouOrderHeaderRow.schemaDigest());
    }

    private <T> PublishedRow<T> requireOne(
            String datasetId,
            String orderId,
            MemberReader<T> reader,
            java.util.function.Predicate<T> match,
            String missingCode,
            String ambiguousCode,
            String table,
            String storageProfileId,
            String schemaDigest
    ) {
        if (orderId == null || orderId.isBlank()) {
            throw new LookupException("TAOBAO_DWD_ORDER_ID_REQUIRED");
        }
        final List<String> versionIds;
        try {
            versionIds = publishedClient.listPublishedVersionIds(datasetId);
        } catch (RuntimeException exception) {
            throw new LookupException("TAOBAO_DWD_PUBLICATION_UNAVAILABLE", exception);
        }
        PublishedRow<T> found = null;
        for (String versionId : versionIds) {
            Optional<PublishedRow<T>> matchInVersion = findInVersion(
                    datasetId, versionId, reader, match, table, storageProfileId, schemaDigest);
            if (matchInVersion.isEmpty()) {
                continue;
            }
            PublishedRow<T> candidate = matchInVersion.get();
            if (found == null) {
                found = candidate;
                continue;
            }
            if (!found.contentDigest().equals(candidate.contentDigest())) {
                throw new LookupException(ambiguousCode);
            }
        }
        if (found == null) {
            throw new LookupException(missingCode);
        }
        return found;
    }

    private <T> Optional<PublishedRow<T>> findInVersion(
            String datasetId,
            String versionId,
            MemberReader<T> reader,
            java.util.function.Predicate<T> match,
            String table,
            String storageProfileId,
            String schemaDigest
    ) {
        PublishedDatasetSnapshot snapshot;
        try {
            snapshot = publishedClient.findPublished(datasetId, versionId).orElse(null);
        } catch (RuntimeException exception) {
            throw new LookupException("TAOBAO_DWD_VERSION_REJECTED", exception);
        }
        if (snapshot == null) {
            return Optional.empty();
        }
        PublishedRow<T> matchRow = null;
        for (PublishedDatasetSnapshot.Member member : snapshot.members()) {
            T row = reader.read(member, table, storageProfileId, schemaDigest);
            if (!match.test(row)) {
                continue;
            }
            if (matchRow != null) {
                throw new LookupException("TAOBAO_DWD_PUBLISHED_MEMBER_AMBIGUOUS");
            }
            matchRow = new PublishedRow<>(versionId, row, contentDigest(row));
        }
        return Optional.ofNullable(matchRow);
    }

    private OdsTaobaoShangouOrderRow read217(
            PublishedDatasetSnapshot.Member member,
            String table,
            String storageProfileId,
            String schemaDigest
    ) {
        Locator locator = parseLocator(member, table, storageProfileId, schemaDigest, "TAOBAO_DWD_217");
        List<OdsTaobaoShangouOrderRow> rows = jdbc.query(SELECT_217_SQL, row217(),
                locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        if (rows.size() != 1) {
            throw new LookupException("TAOBAO_DWD_217_CLAIM_NOT_FOUND");
        }
        OdsTaobaoShangouOrderRow row = rows.getFirst();
        if (member.contentDigest() == null || !row.contentDigest().equalsIgnoreCase(member.contentDigest())) {
            throw new LookupException("TAOBAO_DWD_217_CONTENT_DIGEST_MISMATCH");
        }
        return row;
    }

    private OdsTaobaoOrderDetailQueryRow readDetail(
            PublishedDatasetSnapshot.Member member,
            String table,
            String storageProfileId,
            String schemaDigest
    ) {
        Locator locator = parseLocator(member, table, storageProfileId, schemaDigest, "TAOBAO_DWD_DETAIL");
        List<OdsTaobaoOrderDetailQueryRow> rows = jdbc.query(SELECT_DETAIL_SQL, rowDetail(),
                locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        if (rows.size() != 1) {
            throw new LookupException("TAOBAO_DWD_DETAIL_CLAIM_NOT_FOUND");
        }
        OdsTaobaoOrderDetailQueryRow row = rows.getFirst();
        if (member.contentDigest() == null || !row.contentDigest().equalsIgnoreCase(member.contentDigest())) {
            throw new LookupException("TAOBAO_DWD_DETAIL_CONTENT_DIGEST_MISMATCH");
        }
        return row;
    }

    private DwdTaobaoShangouOrderHeaderRow readHeader(
            PublishedDatasetSnapshot.Member member,
            String table,
            String storageProfileId,
            String schemaDigest
    ) {
        Locator locator = parseLocator(member, table, storageProfileId, schemaDigest, "TAOBAO_DWD_HEADER");
        List<DwdTaobaoShangouOrderHeaderRow> rows = jdbc.query(SELECT_HEADER_SQL, rowHeader(),
                locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        if (rows.size() != 1) {
            throw new LookupException("TAOBAO_DWD_HEADER_CLAIM_NOT_FOUND");
        }
        DwdTaobaoShangouOrderHeaderRow row = rows.getFirst();
        if (member.contentDigest() == null || !row.contentDigest().equalsIgnoreCase(member.contentDigest())) {
            throw new LookupException("TAOBAO_DWD_HEADER_CONTENT_DIGEST_MISMATCH");
        }
        return row;
    }

    private Locator parseLocator(
            PublishedDatasetSnapshot.Member member,
            String table,
            String storageProfileId,
            String schemaDigest,
            String prefix
    ) {
        if (!"DORIS".equals(member.storageEngine()) || !storageProfileId.equals(member.storageProfileId())) {
            throw new LookupException(prefix + "_STORAGE_PROFILE_MISMATCH");
        }
        if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
            throw new LookupException(prefix + "_SCHEMA_DIGEST_MISMATCH");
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
            if (segments.length != 5 || !table.equals(segments[0])) {
                throw new IllegalArgumentException("locator table");
            }
            return new Locator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw new LookupException(prefix + "_PHYSICAL_LOCATOR_INVALID", exception);
        }
    }

    private static String contentDigest(Object row) {
        if (row instanceof OdsTaobaoShangouOrderRow orderRow) {
            return orderRow.contentDigest();
        }
        if (row instanceof OdsTaobaoOrderDetailQueryRow detailRow) {
            return detailRow.contentDigest();
        }
        if (row instanceof DwdTaobaoShangouOrderHeaderRow headerRow) {
            return headerRow.contentDigest();
        }
        throw new LookupException("TAOBAO_DWD_CONTENT_DIGEST_UNSUPPORTED");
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

    private static RowMapper<OdsTaobaoShangouOrderRow> row217() {
        return (rs, rowNum) -> new OdsTaobaoShangouOrderRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("callback_type"), rs.getString("order_id"),
                rs.getString("source_app_id"), rs.getString("shop_id"),
                rs.getString("request_id"), rs.getString("source_event_at"),
                rs.getString("input_ref"), rs.getString("input_version"),
                rs.getString("input_content_type"), rs.getString("raw_payload_sha256"));
    }

    private static RowMapper<OdsTaobaoOrderDetailQueryRow> rowDetail() {
        return (rs, rowNum) -> new OdsTaobaoOrderDetailQueryRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_id"), rs.getString("trigger_source_event_id"),
                rs.getString("trigger_request_id"), rs.getString("source_app_id"),
                rs.getString("query_action"), rs.getString("queried_at"),
                rs.getString("query_http_status"), rs.getString("query_response_json"),
                rs.getString("query_response_sha256"), rs.getString("input_ref"),
                rs.getString("input_version"), rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    private static RowMapper<DwdTaobaoShangouOrderHeaderRow> rowHeader() {
        return (rs, rowNum) -> new DwdTaobaoShangouOrderHeaderRow(
                rs.getString("task_id"), rs.getString("attempt_id"),
                rs.getLong("fencing_token"), rs.getLong("claim_generation"),
                rs.getString("order_id"), rs.getString("shop_id"), rs.getString("source_app_id"),
                rs.getString("raw_order_status"), rs.getString("status_mapping_rule"),
                rs.getString("status_mapping_evidence"), rs.getObject("total_price_cent", Long.class),
                rs.getString("amount_unit"), rs.getString("amount_semantics"),
                rs.getString("amount_evidence"), rs.getString("join_rule"),
                rs.getString("source_217_dataset_version_id"), rs.getString("source_217_task_id"),
                rs.getString("source_217_attempt_id"), rs.getString("source_217_fencing_token"),
                rs.getString("source_217_claim_generation"), rs.getString("source_217_content_digest"),
                rs.getString("source_detail_dataset_version_id"), rs.getString("source_detail_task_id"),
                rs.getString("source_detail_attempt_id"), rs.getString("source_detail_fencing_token"),
                rs.getString("source_detail_claim_generation"), rs.getString("source_detail_content_digest"));
    }

    @FunctionalInterface
    private interface MemberReader<T> {
        T read(PublishedDatasetSnapshot.Member member, String table, String storageProfileId, String schemaDigest);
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
