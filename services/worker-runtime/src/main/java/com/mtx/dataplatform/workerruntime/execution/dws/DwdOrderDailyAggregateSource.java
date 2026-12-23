package com.mtx.dataplatform.workerruntime.execution.dws;

import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.example.MeituanOrderStatusDimension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 订单每日汇总的只读领域服务：从 {@code dwd_meituan_order} 读取一个业务统计日的全部行并聚合。
 *
 * <p><b>为什么这个类持有 {@code JdbcTemplate}</b>：这是业务扩展开发指南允许的形态
 * 「注入无状态领域服务，由领域服务内部持有数据访问组件」。Executor 本身<b>不</b>注入
 * {@code DataSource} / {@code JdbcTemplate}、不拼接 SQL、不写物理表、不推进发布状态。
 * DWD 的读取范围、去重、分桶全部在本类内，因此通用 Worker 代码里没有任何
 * 「美团 / 订单 / 状态桶」概念。</p>
 *
 * <p><b>为什么用一次查询 + Java 聚合，而不是「聚合 SQL + 第二次证据查询」</b>：
 * 三个证据字段必须描述<b>同一批行</b>。若分两次查询，两次之间的 DWD 写入（DWD 是可变表）
 * 会让 {@code dwd_row_count} 与 {@code source_evidence_digest} 覆盖的行集合不一致，
 * 产出一行<b>自身内部矛盾</b>的 DWS 记录 —— 那比「数据范围未冻结」更糟。
 * 一次查询后在本类内聚合，使 {@code dwd_row_count} / {@code latest_source_event_at} /
 * {@code source_evidence_digest} 三者在构造上必然一致。
 * 代价是一次性读入该日全部 DWD 行；当前示例规模（个位数行）无影响，
 * 若未来单日行数过大需改为服务端聚合 + 可复现的行集合校验（见交付报告「已知限制」）。</p>
 *
 * <p><b>时区</b>：{@code stat_date} 是<b>业务统计日</b>，按 {@code Asia/Shanghai} 中国自然日切分，
 * 不按 UTC。区间为左闭右开 {@code [statDate 00:00 +08:00, statDate+1 00:00 +08:00)}，
 * 转成 UTC 后作为<b>绑定参数</b>，不做 SQL 字符串拼接。</p>
 *
 * <p><b>文本序的前置条件（必须显式断言）</b>：区间过滤与去重排序都依赖
 * {@code order_created_at} / {@code source_event_at} 是 {@code VARCHAR} 的<b>字典序</b>比较。
 * 字典序等价时间序<b>仅在格式严格固定时成立</b>：一旦出现小数秒
 * （{@code 2026-12-23T16:00:00.500Z}），{@code t0.isBefore(t1)} 为真但
 * {@code lex(t0, t1)} 为正，顺序反转。因此本类对区间边界与读回的每一行时间列
 * <b>断言固定格式，不匹配即 fail-closed</b>，避免静默失效。</p>
 */
public class DwdOrderDailyAggregateSource {

    private static final Logger log = LoggerFactory.getLogger(DwdOrderDailyAggregateSource.class);

    /** 与 DWD 物理表固定的查询：表名与列名在代码中固定，日期区间只作绑定参数。 */
    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, order_status, status_mapping_evidence,
                   order_created_at, source_event_at
            FROM data_platform_poc.dwd_meituan_order
            WHERE order_created_at >= ?
              AND order_created_at <  ?
            """;

    /** 固定格式断言：ISO-8601 UTC、整秒、恒 20 字符。 */
    private static final Pattern ISO_INSTANT_UTC = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");

    /** 状态分桶：封闭 5 值，与 {@link DwsMeituanOrderStatusDailyRow} 的列一一对应。 */
    private static final String STATUS_ACCEPTED = "ACCEPTED";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_UNVERIFIED = "UNVERIFIED";
    private static final String STATUS_UNKNOWN = "UNKNOWN";

    /**
     * 去重排序键（五级，降序），表达「最晚来源事件」，并保证并列也能收敛到唯一行。
     *
     * <p>为什么必须五级：同一 ODS 行可能被多次 Claim 重复转换，这些行的
     * {@code source_event_at} 相同（已由真实数据证实），而 {@code task_id} 不同。
     * 若只按 {@code source_event_at} 排序，并列行的选择将依赖数据库物理顺序，
     * 结果不可复现。</p>
     */
    private static final Comparator<DwdRow> LATEST_OBSERVATION_FIRST =
            Comparator.comparing(DwdRow::sourceEventAt).reversed()
                    .thenComparing(Comparator.comparing(DwdRow::taskId).reversed())
                    .thenComparing(Comparator.comparing(DwdRow::attemptId).reversed())
                    .thenComparing(Comparator.comparingLong(DwdRow::fencingToken).reversed())
                    .thenComparing(Comparator.comparingLong(DwdRow::claimGeneration).reversed());

    /** 证据摘要排序键（升序），与去重键方向相反：摘要必须与「哪一行最新」无关。 */
    private static final Comparator<DwdRow> EVIDENCE_ORDER =
            Comparator.comparing(DwdRow::taskId)
                    .thenComparing(DwdRow::attemptId)
                    .thenComparingLong(DwdRow::fencingToken)
                    .thenComparingLong(DwdRow::claimGeneration);

    private final JdbcTemplate jdbc;

    public DwdOrderDailyAggregateSource(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource"));
    }

    DwdOrderDailyAggregateSource(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * 把一个 {@code statDate} 换算为 UTC 左闭右开区间。
     *
     * <p>用 Java 计算而不是 Doris 的 {@code CONVERT_TZ}：避免依赖 Doris 函数版本差异，
     * 且边界值成为<b>可断言的绑定参数</b>。</p>
     *
     * @param statDate 业务统计日（{@code Asia/Shanghai}），格式 {@code YYYY-MM-DD}
     */
    public static Window windowOf(String statDate) {
        final LocalDate date;
        try {
            date = LocalDate.parse(Objects.requireNonNull(statDate, "statDate"));
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("MEITUAN_DWS_STAT_DATE_INVALID", exception);
        }
        ZoneId zone = DwsMeituanOrderStatusDailyRow.BUSINESS_ZONE;
        String startUtc = toUtcText(date.atStartOfDay(zone).toInstant());
        String endUtc = toUtcText(date.plusDays(1).atStartOfDay(zone).toInstant());
        // 边界必须符合固定格式，否则字典序比较失效。
        requireFixedFormat(startUtc);
        requireFixedFormat(endUtc);
        return new Window(statDate, startUtc, endUtc);
    }

    /**
     * 读取并聚合一个统计日。
     *
     * @return 该日的聚合结果；<b>该日没有任何 DWD 行时返回 {@link Optional#empty()}</b>
     *         —— 由调用方决定失败，本类不静默产出 0
     */
    public Optional<DailyAggregate> aggregate(String statDate) {
        Window window = windowOf(statDate);
        List<DwdRow> rows;
        try {
            rows = jdbc.query(SELECT_SQL, rowMapper(), window.startUtc(), window.endUtc());
        } catch (RuntimeException exception) {
            throw new DwdAggregateQueryException("MEITUAN_DWS_DWD_QUERY_FAILED", exception);
        }
        if (rows.isEmpty()) {
            // 无法区分「该日确实没有订单」与「DWD 尚未就绪 / 上游失败 / 日期传错」，
            // 因此不产出 0 行事实，交由调用方失败关闭。
            return Optional.empty();
        }
        return Optional.of(aggregateRows(statDate, rows));
    }

    /** 纯函数聚合：不访问数据库，便于单元测试直接固定输入。 */
    static DailyAggregate aggregateRows(String statDate, List<DwdRow> rows) {
        // 去重：每个 order_id 保留「最晚来源事件」那一行。
        List<DwdRow> latestPerOrder = rows.stream()
                .sorted(LATEST_OBSERVATION_FIRST)
                .collect(java.util.stream.Collectors.toMap(
                        DwdRow::orderId,
                        row -> row,
                        // 排序后遇到重复 order_id 时保留先出现的那一行（即最新观测）。
                        (first, second) -> first,
                        java.util.LinkedHashMap::new))
                .values()
                .stream()
                .toList();

        long accepted = 0;
        long completed = 0;
        long cancelled = 0;
        long unverified = 0;
        long unknown = 0;
        long businessUsable = 0;
        for (DwdRow row : latestPerOrder) {
            // 状态归属取去重后该行的 order_status。
            switch (row.orderStatus()) {
                case STATUS_ACCEPTED -> accepted++;
                case STATUS_COMPLETED -> completed++;
                case STATUS_CANCELLED -> cancelled++;
                case STATUS_UNVERIFIED -> unverified++;
                case STATUS_UNKNOWN -> unknown++;
                default -> {
                    // 枚举由 MeituanOrderStatusMapping 封闭定义，理论上不可达。
                    // 若真出现，计入 UNKNOWN 并记异常日志，绝不丢弃（丢行会让恒等式失效）。
                    log.error("Unexpected order_status in DWD, counted as UNKNOWN: orderId={}, orderStatus={}",
                            row.orderId(), row.orderStatus());
                    unknown++;
                }
            }
            // business_usable 由证据等级经共享静态方法判定，不重写映射、不引入 DIM JOIN。
            if (MeituanOrderStatusDimension.isBusinessUsable(row.statusMappingEvidence())) {
                businessUsable++;
            }
        }

        long total = latestPerOrder.size();
        long notBusinessUsable = total - businessUsable;
        // latest_source_event_at 保留原始来源时间语义：直接取 DWD 的 source_event_at 最大值，
        // 不因为统计时区转换而改写它。
        String latestSourceEventAt = rows.stream()
                .map(DwdRow::sourceEventAt)
                .max(Comparator.naturalOrder())
                .orElseThrow(() -> new IllegalStateException("MEITUAN_DWS_LATEST_SOURCE_EVENT_AT_MISSING"));

        return new DailyAggregate(
                statDate,
                // dwd_row_count 是去重前的物理行数：让重复可见，而不是被掩盖。
                rows.size(),
                total,
                accepted, completed, cancelled, unverified, unknown,
                businessUsable, notBusinessUsable,
                latestSourceEventAt,
                evidenceDigest(rows));
    }

    /**
     * 来源证据摘要：贡献行的 Claim 四元组按 (task_id, attempt_id, fencing_token, claim_generation)
     * 升序、以竖线分隔、用换行拼接后的 SHA-256（64 位小写十六进制）。
     *
     * <p>范围是<b>去重前的全部贡献行</b>，与 {@code dwd_row_count} 口径一致 ——
     * 否则「同口径不同结果」无法审计：摘要必须能反查到被计入行数的每一行。</p>
     */
    static String evidenceDigest(List<DwdRow> rows) {
        List<String> lines = new ArrayList<>(rows.size());
        rows.stream()
                .sorted(EVIDENCE_ORDER)
                .forEach(row -> lines.add(row.taskId() + "|" + row.attemptId()
                        + "|" + row.fencingToken() + "|" + row.claimGeneration()));
        // 行间用 "\n" 连接，无尾随换行。
        return sha256Hex(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
    }

    private static RowMapper<DwdRow> rowMapper() {
        return (rs, rowNum) -> new DwdRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                requireFixedFormat(rs.getString("order_created_at")),
                requireFixedFormat(rs.getString("source_event_at")));
    }

    private static String requireFixedFormat(String value) {
        if (value == null || !ISO_INSTANT_UTC.matcher(value).matches()) {
            // 失败关闭：格式不符意味着字典序不再等价时间序，区间过滤与去重排序都会静默出错。
            throw new IllegalArgumentException("MEITUAN_DWS_TIMESTAMP_FORMAT_UNSUPPORTED:" + value);
        }
        return value;
    }

    private static String toUtcText(Instant instant) {
        return instant.toString();
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /** 一个统计日对应的 UTC 左闭右开区间。 */
    public record Window(String statDate, String startUtc, String endUtc) {
    }

    /** 一行参与汇总的 DWD 数据（只取汇总需要的列）。 */
    public record DwdRow(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String orderId,
            String orderStatus,
            String statusMappingEvidence,
            String orderCreatedAt,
            String sourceEventAt) {
    }

    /** 一个统计日的聚合结果（尚未做恒等式校验，由调用方校验）。 */
    public record DailyAggregate(
            String statDate,
            long dwdRowCount,
            long orderCountTotal,
            long orderCountAccepted,
            long orderCountCompleted,
            long orderCountCancelled,
            long orderCountUnverified,
            long orderCountUnknown,
            long orderCountBusinessUsable,
            long orderCountNotBusinessUsable,
            String latestSourceEventAt,
            String sourceEvidenceDigest) {
    }

    /** DWD 读取失败（连接、SQL、格式断言）。 */
    public static class DwdAggregateQueryException extends RuntimeException {
        public DwdAggregateQueryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
