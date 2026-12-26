package com.mtx.dataplatform.workerruntime.execution.ads;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * ADS 指标的只读取数服务：从<b>已发布 DWS Manifest 成员</b>读取一个统计日的订单计数。
 *
 * <p><b>为什么不能直接扫描 DWS 整张物理表（本类存在的根本原因）</b>：
 * {@code dws_meituan_order_status_daily} 里的物理行由 Claim 四元组标识，同一 {@code stat_date}
 * 可因重跑存在多行，其中可能有<b>从未发布、发布失败或已被回滚</b>的行。若按
 * {@code WHERE stat_date = ?} 全表扫描，就会把这些行当作合法输入 ——
 * 那等于<b>绕过发布边界</b>，产出的指标无法追溯到任何已发布版本。</p>
 *
 * <p><b>本类的读取边界（三步，缺一不可）</b>：</p>
 * <ol>
 *   <li><b>只取成员集合</b>：向 Platform Management 索取 DWS 数据集当前已发布版本的快照，
 *       以快照携带的 Manifest 成员为准。成员之外的物理行一律不可见。</li>
 *   <li><b>逐个成员精确读取</b>：按成员 locator 里的 Claim 四元组读取<b>恰好一行</b>，
 *       并核对 {@code schemaDigest} 与 {@code contentDigest} 与该成员声明一致。
 *       摘要不符说明物理行不是发布时那一行，必须失败而不是继续使用。</li>
 *   <li><b>按统计日筛选</b>：{@code stat_date} 是 VALUE 列、不在 locator 中，
 *       因此先精确读取再按日期筛选。这一步只缩小集合，不引入任何排序或「取最新」语义。</li>
 * </ol>
 *
 * <p><b>一致性收敛（业务规则，不是平台规则）</b>：同一 {@code stat_date} 可能对应多条已发布
 * DWS 行。只有它们的<b>业务值元组完全一致</b>时才收敛为一条指标；不一致即
 * {@link InconsistentDwsInputException}，任务失败、不写 ADS 行。
 * 平台不提供跨独立运行的行级新旧仲裁（{@code claim_generation} 不能跨 work_item 比较，
 * {@code task_id} 是随机 UUID），因此<b>绝不挑选其中一条</b>。</p>
 *
 * <p><b>为什么不重新计算</b>：{@code order_count_*} 与 {@code source_evidence_digest} 直接取自
 * DWS 行，本类不做加总、不做去重、不引入 DIM JOIN。ADS 层是发布副本，不是第二套口径。</p>
 *
 * <p><b>本类持有 {@code JdbcTemplate} 是允许形态</b>：与 {@code DwdOrderDailyAggregateSource}
 * 完全一致 —— 业务领域服务可持有数据访问组件，Executor 本身不注入 {@code DataSource}
 * 也不拼 SQL。</p>
 */
public class AdsPublishedDwsOrderDailySource {

    private static final Logger log = LoggerFactory.getLogger(AdsPublishedDwsOrderDailySource.class);

    /** 与 DWS 物理表固定的读取语句：表名与列名在代码中固定，Claim 四元组只作绑定参数。 */
    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, aggregate_rule_version,
                   dwd_row_count, order_count_total,
                   order_count_accepted, order_count_completed, order_count_cancelled,
                   order_count_unverified, order_count_unknown,
                   order_count_business_usable, order_count_not_business_usable,
                   latest_source_event_at, source_evidence_digest
            FROM data_platform_poc.dws_meituan_order_status_daily
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private static final String DATABASE = "data_platform_poc";
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");

    /** 证据摘要排序：只用于让「哪几条 DWS 行参与了收敛」可复现，不表达新旧。 */
    private static final Comparator<PublishedDwsDailyRow> EVIDENCE_ORDER =
            Comparator.comparing(PublishedDwsDailyRow::taskId)
                    .thenComparing(PublishedDwsDailyRow::attemptId)
                    .thenComparingLong(PublishedDwsDailyRow::fencingToken)
                    .thenComparingLong(PublishedDwsDailyRow::claimGeneration);

    private final JdbcTemplate jdbc;
    private final PublishedDatasetVersionClient publishedClient;

    public AdsPublishedDwsOrderDailySource(DataSource dataSource, PublishedDatasetVersionClient publishedClient) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), publishedClient);
    }

    AdsPublishedDwsOrderDailySource(JdbcTemplate jdbc, PublishedDatasetVersionClient publishedClient) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.publishedClient = Objects.requireNonNull(publishedClient, "publishedClient");
    }

    /**
     * 读取一个统计日的已发布 DWS 输入并做一致性收敛。
     *
     * @return 收敛后的指标输入；该日<b>没有已发布 DWS 行</b>时返回 {@link Optional#empty()}，
     *         由调用方失败关闭（不静默产出 0）
     * @throws InconsistentDwsInputException 同一统计日的已发布 DWS 行业务值不一致
     * @throws DwsPublishedInputException    读取已发布输入失败（控制面不可用、物理行缺失、摘要不符）
     */
    public Optional<ConsistentDailyMetric> readDailyMetric(String statDate) {
        requireStatDate(statDate);

        final PublishedDatasetSnapshot snapshot;
        try {
            snapshot = publishedClient.findPublished(AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID)
                    .orElseThrow(() -> new DwsPublishedInputException(
                            "ADS_DWS_SOURCE_NOT_PUBLISHED"));
        } catch (DwsPublishedInputException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            // 控制面不可用与「没有已发布版本」是两件不同的事，错误码必须可区分。
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_PUBLICATION_UNAVAILABLE", exception);
        }

        List<PublishedDwsDailyRow> matched = new ArrayList<>();
        for (PublishedDatasetSnapshot.Member member : snapshot.members()) {
            PublishedDwsDailyRow row = readMember(member);
            if (statDate.equals(row.statDate())) {
                matched.add(row);
            }
        }
        if (matched.isEmpty()) {
            // 无法区分「该日确实没有已发布数据」与「上游尚未发布 / 日期传错」，
            // 因此不产出 0 指标，交由调用方失败关闭。
            return Optional.empty();
        }
        return Optional.of(converge(statDate, matched));
    }

    /**
     * 读取一个 Manifest 成员对应的物理行，并核对该成员声明的结构摘要与内容摘要。
     *
     * <p>摘要核验是本类「只消费已发布成员」的关键：即使 locator 指向的物理行存在，
     * 只要它的内容与发布时的证据不同，就不能被当作已发布输入。</p>
     */
    private PublishedDwsDailyRow readMember(PublishedDatasetSnapshot.Member member) {
        Locator locator = parseLocator(member);
        if (!DwsMeituanOrderStatusDailyRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_SCHEMA_DIGEST_MISMATCH");
        }

        final List<DwsMeituanOrderStatusDailyRow> rows;
        try {
            rows = jdbc.query(SELECT_SQL, rowMapper(),
                    locator.taskId(), locator.attemptId(),
                    locator.fencingToken(), locator.claimGeneration());
        } catch (RuntimeException exception) {
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_QUERY_FAILED", exception);
        }
        if (rows.isEmpty()) {
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_ROW_NOT_FOUND");
        }
        if (rows.size() != 1) {
            // Claim 四元组是 UNIQUE KEY，返回多行说明物理表约束被破坏。
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_ROW_AMBIGUOUS");
        }

        DwsMeituanOrderStatusDailyRow row = rows.getFirst();
        if (member.contentDigest() == null
                || !member.contentDigest().equalsIgnoreCase(row.contentDigest())) {
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_CONTENT_DIGEST_MISMATCH");
        }
        return new PublishedDwsDailyRow(
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.statDate(), row.aggregateRuleVersion(),
                row.orderCountTotal(), row.orderCountBusinessUsable(), row.orderCountNotBusinessUsable(),
                row.sourceEvidenceDigest());
    }

    /**
     * 一致性收敛：业务值元组必须完全一致，否则失败。
     *
     * <p>元组取 {@code (aggregate_rule_version, order_count_total, order_count_business_usable,
     * order_count_not_business_usable, source_evidence_digest)}。把规则版本与来源证据摘要也纳入比较
     * 是刻意的：不同口径、或由不同 DWD 行集合算出的两个「看起来一样」的计数不应被静默合并。</p>
     */
    private static ConsistentDailyMetric converge(String statDate, List<PublishedDwsDailyRow> rows) {
        PublishedDwsDailyRow first = rows.getFirst();
        for (PublishedDwsDailyRow candidate : rows) {
            if (!first.hasSameBusinessValues(candidate)) {
                // 不猜测哪一条「更新」：直接失败，让上游重跑或人工介入。
                throw new InconsistentDwsInputException(
                        "ADS_DWS_SOURCE_INCONSISTENT_DAILY_VALUES",
                        statDate, rows.size());
            }
        }
        // 可用性恒等式继承自 DWS 已批准的可用性口径（usable + not_usable == total），
        // 由 ADS 行契约的同一静态方法校验，不在此重写一份判定。
        AdsMeituanOrderDailyMetricRow.requireInvariants(
                first.orderCountTotal(), first.orderCountBusinessUsable(),
                first.orderCountNotBusinessUsable());

        // 证据摘要直接取自 DWS 行（已纳入一致性比较，因此所有收敛行同值），
        // 不在此重新计算 —— ADS 层不产生第二套口径。
        String evidenceDigest = first.sourceEvidenceDigest();
        log.debug("ADS consumed {} published DWS row(s) for statDate={}, dwsEvidenceDigest={}",
                rows.size(), statDate, evidenceDigest);

        return new ConsistentDailyMetric(
                statDate,
                first.orderCountTotal(),
                first.orderCountBusinessUsable(),
                first.orderCountNotBusinessUsable(),
                rows.size(),
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                first.aggregateRuleVersion(),
                evidenceDigest,
                rows.stream().sorted(EVIDENCE_ORDER)
                        .map(PublishedDwsDailyRow::claimIdentity).toList());
    }

    /**
     * 解析并校验一个 DWS 成员的物理定位符。
     *
     * <p>只接受固定库、固定表、恰好 5 段路径与正整数 Claim 身份；表名必须逐字等于 DWS 表名。
     * 定位符不得携带凭据、端口、查询串或片段 —— 它只能标识一行，不能选择连接。</p>
     */
    private static Locator parseLocator(PublishedDatasetSnapshot.Member member) {
        if (!"DORIS".equals(member.storageEngine())
                || !DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_STORAGE_PROFILE_MISMATCH");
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
            if (segments.length != 5 || !DwsMeituanOrderStatusDailyRow.TABLE.equals(segments[0])) {
                throw new IllegalArgumentException("Doris locator must identify one DWS daily row");
            }
            return new Locator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw new DwsPublishedInputException("ADS_DWS_SOURCE_PHYSICAL_LOCATOR_INVALID", exception);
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
        if (statDate == null || !statDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new IllegalArgumentException("ADS_DWS_SOURCE_STAT_DATE_INVALID");
        }
        try {
            java.time.LocalDate.parse(statDate);
        } catch (java.time.format.DateTimeParseException exception) {
            throw new IllegalArgumentException("ADS_DWS_SOURCE_STAT_DATE_INVALID", exception);
        }
    }

    private static RowMapper<DwsMeituanOrderStatusDailyRow> rowMapper() {
        return (rs, rowNum) -> new DwsMeituanOrderStatusDailyRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("stat_date"),
                rs.getString("aggregate_rule_version"),
                rs.getLong("dwd_row_count"),
                rs.getLong("order_count_total"),
                rs.getLong("order_count_accepted"),
                rs.getLong("order_count_completed"),
                rs.getLong("order_count_cancelled"),
                rs.getLong("order_count_unverified"),
                rs.getLong("order_count_unknown"),
                rs.getLong("order_count_business_usable"),
                rs.getLong("order_count_not_business_usable"),
                rs.getString("latest_source_event_at"),
                rs.getString("source_evidence_digest"));
    }

    private record Locator(String taskId, String attemptId, long fencingToken, long claimGeneration) {
    }

    /**
     * 一条参与收敛的已发布 DWS 行（只保留 ADS 需要的列）。
     *
     * <p>{@code dwdRowCount} 等 DWS 独有列<b>刻意不携带</b>：ADS 不使用它们，
     * 携带会诱导下游误以为 ADS 暴露了重复规模。</p>
     */
    public record PublishedDwsDailyRow(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String statDate,
            String aggregateRuleVersion,
            long orderCountTotal,
            long orderCountBusinessUsable,
            long orderCountNotBusinessUsable,
            String sourceEvidenceDigest
    ) {
        /**
         * 业务值元组比较：口径版本 + 三个计数 + 来源证据摘要。
         *
         * <p>Claim 四元组不参与比较 —— 它标识「哪一次运行」，不标识「业务值是否相同」。</p>
         */
        boolean hasSameBusinessValues(PublishedDwsDailyRow other) {
            return aggregateRuleVersion.equals(other.aggregateRuleVersion)
                    && orderCountTotal == other.orderCountTotal
                    && orderCountBusinessUsable == other.orderCountBusinessUsable
                    && orderCountNotBusinessUsable == other.orderCountNotBusinessUsable
                    && sourceEvidenceDigest.equals(other.sourceEvidenceDigest);
        }

        String claimIdentity() {
            return taskId + "|" + attemptId + "|" + fencingToken + "|" + claimGeneration;
        }
    }

    /** 收敛后的指标输入（尚未注入 Claim 身份）。 */
    public record ConsistentDailyMetric(
            String statDate,
            long orderCountTotal,
            long orderCountBusinessUsable,
            long orderCountNotBusinessUsable,
            long sourceDwsRowCount,
            String sourceDatasetId,
            String sourceAggregateRuleVersion,
            String sourceDwsEvidenceDigest,
            List<String> consumedClaimIdentities
    ) {
        public ConsistentDailyMetric {
            consumedClaimIdentities = List.copyOf(consumedClaimIdentities);
        }

        /** 参与收敛的 DWS 行数必须与列出的身份数量一致，避免两处口径漂移。 */
        public Set<String> distinctClaimIdentities() {
            return new LinkedHashSet<>(consumedClaimIdentities);
        }
    }

    /** 已发布 DWS 输入不可用（控制面、物理行或摘要证据问题）。 */
    public static class DwsPublishedInputException extends RuntimeException {
        public DwsPublishedInputException(String message) {
            super(message);
        }

        public DwsPublishedInputException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 同一统计日的已发布 DWS 行业务值不一致：必须失败，不得挑选其中一条。 */
    public static class InconsistentDwsInputException extends RuntimeException {
        private final String statDate;
        private final int observedRowCount;

        public InconsistentDwsInputException(String message, String statDate, int observedRowCount) {
            super(message);
            this.statDate = statDate;
            this.observedRowCount = observedRowCount;
        }

        public String statDate() {
            return statDate;
        }

        public int observedRowCount() {
            return observedRowCount;
        }
    }
}
