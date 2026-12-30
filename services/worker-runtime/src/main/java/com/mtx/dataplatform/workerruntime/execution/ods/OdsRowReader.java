package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 *   <li>SELECT 由 {@link OdsRowTableSource} 固定，Claim 四元组只作为绑定参数，不存在拼接；</li>
 *   <li>只读，不写任何表；</li>
 *   <li>返回 0 行 → 明确错误（不返回空对象）；返回多行 → 明确错误（不静默取第一行）。</li>
 * </ol>
 *
 * <p><b>与既有 Writer 的关系</b>：复用同一个 {@code dorisDataSource}，不创建第二套连接池。</p>
 */
public class OdsRowReader {

    private final JdbcTemplate jdbc;
    private final Map<String, OdsRowTableSource> sourcesByTable;

    public OdsRowReader(DataSource dataSource, List<OdsRowTableSource> sources) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource")), sources);
    }

    OdsRowReader(JdbcTemplate jdbc, List<OdsRowTableSource> sources) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.sourcesByTable = index(sources);
    }

    private static Map<String, OdsRowTableSource> index(List<OdsRowTableSource> sources) {
        Objects.requireNonNull(sources, "sources");
        Map<String, OdsRowTableSource> indexed = new LinkedHashMap<>();
        for (OdsRowTableSource source : sources) {
            Objects.requireNonNull(source, "ods row table source");
            String table = source.table();
            if (table == null || table.isBlank()) {
                throw new IllegalStateException("INVALID_ODS_ROW_TABLE_SOURCE:"
                        + source.getClass().getName());
            }
            OdsRowTableSource previous = indexed.putIfAbsent(table, source);
            if (previous != null) {
                throw new IllegalStateException("DUPLICATE_ODS_ROW_TABLE_SOURCE:" + table
                        + " [declared by " + previous.getClass().getName()
                        + " and " + source.getClass().getName() + "]"
                        + "; each table must have exactly one source");
            }
        }
        return Map.copyOf(indexed);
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
        OdsRowTableSource source = sourcesByTable.get(reference.table());
        if (source == null) {
            throw new IllegalArgumentException("ODS_ROW_TABLE_UNSUPPORTED:" + reference.table());
        }
        List<String> rows = jdbc.query(source.selectSql(),
                (rs, rowNum) -> source.toJson(rs),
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
