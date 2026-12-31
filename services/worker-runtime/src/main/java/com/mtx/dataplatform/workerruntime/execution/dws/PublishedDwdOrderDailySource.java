package com.mtx.dataplatform.workerruntime.execution.dws;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderReadModel;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 订单每日汇总的<b>已发布 DWD 输入源</b>：只从 DWD 已发布 Manifest 成员读取，并核验摘要证据。
 *
 * <p><b>为什么不能直接扫描 {@code dwd_meituan_order}（本类存在的根本原因）</b>：
 * DWD 物理行由 Claim 四元组标识，同一 {@code order_id} 可因重跑存在多行，其中可能有
 * <b>从未发布、发布失败或已被回退</b>的行。若按 {@code WHERE order_created_at BETWEEN ? AND ?}
 * 全表扫描，就会把这些行当作合法输入 —— 那等于<b>绕过发布边界</b>，
 * 产出的 DWS 汇总无法追溯到任何已发布版本。因此读取路径只认已发布成员。</p>
 *
 * <p><b>本类的读取边界（四步，缺一不可）</b>：</p>
 * <ol>
 *   <li><b>枚举已发布版本</b>：向 Platform Management 索取 DWD 数据集<b>全部</b>已成功发布的版本标识，
 *       再逐个解析出各自的 Manifest 成员。成员之外的物理行一律不可见。</li>
 *   <li><b>按 Claim 四元组精确读取</b>：每个成员按其 locator 中的四元组读取<b>恰好一行</b>，
 *       不返回多行、不「取第一条」。</li>
 *   <li><b>核验摘要证据</b>：{@code schemaDigest} 必须等于 {@link DwdMeituanOrderRow#schemaDigest()}，
 *       {@code contentDigest} 必须等于读回整行的 {@link DwdMeituanOrderRow#contentDigest()}。
 *       任一不符说明物理行不是发布时那一行，必须失败。</li>
 *   <li><b>按统计日筛选并做一致性收敛</b>：{@code order_created_at} 是 VALUE 列、不在 locator 中，
 *       因此先精确读取再按业务日窗口筛选；同一订单同一来源时刻出现互相矛盾的已发布观测时
 *       失败关闭，不靠 {@code task_id} 排序猜测。</li>
 * </ol>
 *
 * <p><b>为什么要枚举「全部」已发布版本，而不是只读当前 Pointer</b>：DWD 是
 * 「一个订单一次来源观测一行」的事实表，当前发布实践是<b>一次发布一个成员</b>（版本=一行）。
 * 若只读当前 Pointer，汇总就只能看到<b>最后一个被发布的订单</b>，其余已发布事实会消失 ——
 * 那不是「更严格」，而是「统计口径错误」。因此输入集合 = 全部已发布成员的并集。
 * 这与被替换掉的整表扫描在<b>语义上等价</b>，差别只在「未发布行不再可见」。
 * 代价是读取规模随已发布版本数线性增长（见类注释末的已知限制）。</p>
 *
 * <p><b>同一 Claim 四元组只读一次</b>：同一物理行可能被多个已发布版本引用（重复发布同一行）。
 * 按 Claim 四元组去重后，{@code dwd_row_count} 才等于<b>贡献的物理行数</b>，
 * 不会被「同一行被发布多次」虚增。</p>
 *
 * <p><b>本类持有 {@code JdbcTemplate} 是允许形态</b>：与
 * {@code AdsPublishedDwsOrderDailySource} 完全一致 —— 业务领域服务可持有数据访问组件，
 * Executor 本身不注入 {@code DataSource} 也不拼 SQL。</p>
 *
 * <p><b>已知限制</b>：当前平台是「一版本一成员」发布模型，本类只能按版本逐个读取成员，
 * 因此单日汇总的读取次数与 DWD 已发布版本数成正比。若未来 DWD 改为「一版本多成员」
 * （{@code PublishedDatasetSnapshot.members()} 已支持列表），本类可只读一次当前 Pointer，
 * 无需改动聚合口径。</p>
 */
public class PublishedDwdOrderDailySource {

    private static final Logger log = LoggerFactory.getLogger(PublishedDwdOrderDailySource.class);

    /** DWD 数据集标识；与 {@code DwdMeituanOrderReadModel.DATASET_ID} 逐字相等。 */
    static final String DWD_DATASET_ID = DwdMeituanOrderReadModel.DATASET_ID;

    /** 与 DWD 物理表固定的读取语句：表名与列名在代码中固定，Claim 四元组只作绑定参数。 */
    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, source_app_id, poi_code, poi_name,
                   raw_status, order_status, status_mapping_evidence, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dwd_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private static final String DATABASE = "data_platform_poc";
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern STAT_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private final JdbcTemplate jdbc;
    private final PublishedDatasetVersionClient publishedClient;

    public PublishedDwdOrderDailySource(DataSource dataSource, PublishedDatasetVersionClient publishedClient) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), publishedClient);
    }

    PublishedDwdOrderDailySource(JdbcTemplate jdbc, PublishedDatasetVersionClient publishedClient) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.publishedClient = Objects.requireNonNull(publishedClient, "publishedClient");
    }

    /**
     * 读取一个统计日的<b>已发布</b> DWD 输入并做一致性校验，然后按既有口径聚合。
     *
     * @return 聚合结果；该统计日<b>没有任何已发布 DWD 行</b>时返回 {@link Optional#empty()}，
     *         由调用方失败关闭（不静默产出 0）
     * @throws DwdPublishedInputException      控制面不可用、无已发布输入、成员缺失、
     *                                         摘要不符或 locator 非法
     * @throws InconsistentDwdInputException   同一订单同一来源时刻出现互相矛盾的已发布观测
     */
    public Optional<DwdOrderDailyAggregateSource.DailyAggregate> aggregate(String statDate) {
        requireStatDate(statDate);
        // 窗口换算在读取之前完成：非法日期不得触发任何远程调用或数据库查询。
        DwdOrderDailyAggregateSource.Window window = DwdOrderDailyAggregateSource.windowOf(statDate);

        Map<String, DwdObservation> observations = readPublishedObservations();
        List<DwdOrderDailyAggregateSource.DwdRow> rows = new ArrayList<>();
        for (DwdObservation observation : observations.values()) {
            // 统计日按订单创建时间归属：与既有时区口径一致，只缩小集合，不引入排序或「取最新」。
            if (observation.row().orderCreatedAt().compareTo(window.startUtc()) >= 0
                    && observation.row().orderCreatedAt().compareTo(window.endUtc()) < 0) {
                rows.add(observation.toDwdRow());
            }
        }
        if (rows.isEmpty()) {
            // 无法区分「该日确实没有已发布订单」与「DWD 尚未发布 / 日期传错」，
            // 因此不产出 0 行事实，交由调用方失败关闭。
            return Optional.empty();
        }
        requireConsistentObservations(statDate, rows);
        log.debug("DWS consumed {} published DWD row(s) for statDate={}", rows.size(), statDate);
        return Optional.of(DwdOrderDailyAggregateSource.aggregateRows(statDate, rows));
    }

    /**
     * 读取全部已发布 DWD 成员对应的物理行，按 Claim 四元组去重。
     *
     * <p>去重键是 Claim 四元组而不是 {@code order_id}：同一个订单的不同来源观测是
     * <b>两条不同的已发布事实</b>，必须都参与聚合（去重发生在聚合口径内，按
     * {@code source_event_at} 取最晚观测）。</p>
     */
    private Map<String, DwdObservation> readPublishedObservations() {
        final List<String> versionIds;
        try {
            versionIds = publishedClient.listPublishedVersionIds(DWD_DATASET_ID);
        } catch (RuntimeException exception) {
            // 控制面不可用与「没有已发布版本」是两件不同的事，错误码必须可区分。
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_PUBLICATION_UNAVAILABLE", exception);
        }
        if (versionIds == null || versionIds.isEmpty()) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_INPUT_NOT_PUBLISHED");
        }

        Map<String, DwdObservation> observations = new LinkedHashMap<>();
        for (String versionId : versionIds) {
            final PublishedDatasetSnapshot snapshot;
            try {
                snapshot = publishedClient.findPublished(DWD_DATASET_ID, versionId)
                        .orElseThrow(() -> new DwdPublishedInputException(
                                "MEITUAN_DWS_DWD_VERSION_UNRESOLVABLE"));
            } catch (DwdPublishedInputException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                throw new DwdPublishedInputException(
                        "MEITUAN_DWS_DWD_PUBLICATION_UNAVAILABLE", exception);
            }
            for (PublishedDatasetSnapshot.Member member : snapshot.members()) {
                DwdObservation observation = readMember(member);
                // 同一物理行被多个版本引用时只保留一条，避免虚增 dwd_row_count。
                observations.putIfAbsent(observation.claimIdentity(), observation);
            }
        }
        if (observations.isEmpty()) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_INPUT_NOT_PUBLISHED");
        }
        return observations;
    }

    /**
     * 读取一个 Manifest 成员对应的物理行，并核对该成员声明的结构摘要与内容摘要。
     *
     * <p>摘要核验是本类「只消费已发布成员」的关键：即使 locator 指向的物理行存在，
     * 只要它的内容与发布时的证据不同，就不能被当作已发布输入。</p>
     */
    private DwdObservation readMember(PublishedDatasetSnapshot.Member member) {
        Locator locator = parseLocator(member);
        if (!DwdMeituanOrderRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_SCHEMA_DIGEST_MISMATCH");
        }

        final List<DwdMeituanOrderRow> rows;
        try {
            rows = jdbc.query(SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(),
                    locator.fencingToken(), locator.claimGeneration());
        } catch (RuntimeException exception) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_QUERY_FAILED", exception);
        }
        if (rows.isEmpty()) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_ROW_NOT_FOUND");
        }
        if (rows.size() != 1) {
            // Claim 四元组是 UNIQUE KEY，返回多行说明物理表约束被破坏。
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_ROW_AMBIGUOUS");
        }

        DwdMeituanOrderRow row = rows.getFirst();
        if (member.contentDigest() == null
                || !member.contentDigest().equalsIgnoreCase(row.contentDigest())) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_CONTENT_DIGEST_MISMATCH");
        }
        // 时间列格式是「字典序等价时间序」的前提，必须在进入聚合前断言。
        DwdOrderDailyAggregateSource.requireFixedFormat(row.orderCreatedAt());
        DwdOrderDailyAggregateSource.requireFixedFormat(row.sourceEventAt());
        return new DwdObservation(
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(), row);
    }

    /**
     * 一致性校验：同一 {@code order_id} + 同一 {@code source_event_at} 的多个已发布观测
     * 必须给出相同的业务值。
     *
     * <p><b>为什么必须失败而不是「取其中一条」</b>：聚合口径按
     * {@code (source_event_at, task_id, attempt_id, fencing_token, claim_generation)} 降序去重。
     * 当同一时刻出现两条状态不同的已发布观测时，该排序<b>无法</b>判断哪个状态正确 ——
     * {@code task_id} 是随机 UUID，不代表时间先后。此时「收敛到一行」等于由 UUID 字典序
     * 决定订单状态归属，属于不可接受的猜测。因此失败关闭，由上游重跑或人工介入。</p>
     *
     * <p>参与比较的业务值：{@code order_status}、{@code status_mapping_evidence}、
     * {@code order_created_at}。Claim 四元组不参与比较 —— 它标识「哪一次运行」，
     * 不标识「业务值是否相同」。</p>
     */
    private static void requireConsistentObservations(
            String statDate, List<DwdOrderDailyAggregateSource.DwdRow> rows) {
        Map<String, DwdOrderDailyAggregateSource.DwdRow> seen = new LinkedHashMap<>();
        for (DwdOrderDailyAggregateSource.DwdRow row : rows) {
            String key = row.orderId() + "|" + row.sourceEventAt();
            DwdOrderDailyAggregateSource.DwdRow previous = seen.putIfAbsent(key, row);
            if (previous != null && !hasSameBusinessValues(previous, row)) {
                throw new InconsistentDwdInputException(
                        "MEITUAN_DWS_DWD_INPUT_INCONSISTENT", statDate, row.orderId(), row.sourceEventAt());
            }
        }
    }

    private static boolean hasSameBusinessValues(
            DwdOrderDailyAggregateSource.DwdRow first, DwdOrderDailyAggregateSource.DwdRow second) {
        return first.orderStatus().equals(second.orderStatus())
                && first.statusMappingEvidence().equals(second.statusMappingEvidence())
                && first.orderCreatedAt().equals(second.orderCreatedAt());
    }

    /**
     * 解析并校验一个 DWD 成员的物理定位符。
     *
     * <p>只接受固定库、固定表、恰好 5 段路径与正整数 Claim 身份；表名必须逐字等于 DWD 表名。
     * 定位符不得携带凭据、端口、查询串或片段 —— 它只能标识一行，不能选择连接。</p>
     */
    private static Locator parseLocator(PublishedDatasetSnapshot.Member member) {
        if (!"DORIS".equals(member.storageEngine())
                || !DwdMeituanOrderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_STORAGE_PROFILE_MISMATCH");
        }
        if (!DwdMeituanOrderRow.TABLE.equals(member.objectKey())
                || !DwdMeituanOrderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_MANIFEST_EVIDENCE_INVALID");
        }
        try {
            URI uri = URI.create(member.physicalLocator());
            if (!"doris".equals(uri.getScheme())
                    || !DATABASE.equals(uri.getRawAuthority())
                    || uri.getRawUserInfo() != null
                    || uri.getPort() != -1
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("Doris locator authority is not allowed");
            }
            String path = uri.getRawPath();
            if (path == null || !path.startsWith("/") || path.endsWith("/") || path.contains("%")) {
                throw new IllegalArgumentException("Doris locator path is not canonical");
            }
            String[] segments = path.substring(1).split("/", -1);
            if (segments.length != 5 || !DwdMeituanOrderRow.TABLE.equals(segments[0])) {
                throw new IllegalArgumentException("Doris locator must identify one DWD row");
            }
            return new Locator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw new DwdPublishedInputException("MEITUAN_DWS_DWD_PHYSICAL_LOCATOR_INVALID", exception);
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

    private static void requireStatDate(String statDate) {
        if (statDate == null || !STAT_DATE.matcher(statDate).matches()) {
            throw new IllegalArgumentException("MEITUAN_DWS_STAT_DATE_INVALID");
        }
        try {
            java.time.LocalDate.parse(statDate);
        } catch (java.time.format.DateTimeParseException exception) {
            throw new IllegalArgumentException("MEITUAN_DWS_STAT_DATE_INVALID", exception);
        }
    }

    /** 整行读取：必须取全部 26 列，否则无法重算 {@code contentDigest} 与发布证据比对。 */
    private static RowMapper<DwdMeituanOrderRow> rowMapper() {
        return (rs, rowNum) -> new DwdMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("raw_pay_type"),
                rs.getString("total_amount_yuan"),
                rs.getString("original_amount_yuan"),
                rs.getString("shipping_fee_yuan"),
                // 可空列必须用 getObject：getLong 会把 NULL 静默读成 0，等于伪造金额。
                rs.getObject("online_payment_cent", Long.class),
                rs.getObject("poi_receive_cent", Long.class),
                rs.getObject("logistics_fee_cent", Long.class),
                rs.getObject("platform_service_fee_cent", Long.class),
                rs.getInt("item_count"),
                rs.getString("order_created_at"),
                rs.getString("source_event_at"),
                rs.getString("source_updated_at"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }

    private record Locator(String taskId, String attemptId, long fencingToken, long claimGeneration) {
    }

    /**
     * 一条已发布的 DWD 观测。
     *
     * <p>保留整行 {@link DwdMeituanOrderRow} 而不是只保留聚合需要的列：摘要核验必须覆盖
     * 全部 26 列，裁列会让 {@code contentDigest} 无法与发布证据比对。</p>
     */
    private record DwdObservation(
            String taskId, String attemptId, long fencingToken, long claimGeneration,
            DwdMeituanOrderRow row) {

        String claimIdentity() {
            return taskId + "|" + attemptId + "|" + fencingToken + "|" + claimGeneration;
        }

        DwdOrderDailyAggregateSource.DwdRow toDwdRow() {
            return new DwdOrderDailyAggregateSource.DwdRow(
                    taskId, attemptId, fencingToken, claimGeneration,
                    row.orderId(), row.orderStatus(), row.statusMappingEvidence(),
                    row.orderCreatedAt(), row.sourceEventAt());
        }
    }

    /** 已发布 DWD 输入不可用（控制面、物理行或摘要证据问题）。 */
    public static class DwdPublishedInputException extends RuntimeException {
        public DwdPublishedInputException(String message) {
            super(message);
        }

        public DwdPublishedInputException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 同一订单同一来源时刻的已发布观测互相矛盾：必须失败，不得挑选其中一条。 */
    public static class InconsistentDwdInputException extends RuntimeException {
        private final String statDate;
        private final String orderId;
        private final String sourceEventAt;

        public InconsistentDwdInputException(
                String message, String statDate, String orderId, String sourceEventAt) {
            super(message);
            this.statDate = statDate;
            this.orderId = orderId;
            this.sourceEventAt = sourceEventAt;
        }

        public String statDate() {
            return statDate;
        }

        public String orderId() {
            return orderId;
        }

        public String sourceEventAt() {
            return sourceEventAt;
        }
    }
}
