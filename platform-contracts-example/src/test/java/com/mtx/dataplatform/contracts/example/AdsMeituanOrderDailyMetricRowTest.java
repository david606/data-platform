package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AdsMeituanOrderDailyMetricRow} 与 {@link AdsMeituanOrderDailyMetricReadModel} 的一致性测试。
 *
 * <p><b>关键覆盖</b>：13 列全部 NOT NULL、Claim 四元组是 KEY、规范化字节顺序、来源行数必须为正、
 * 恒等式、契约字段与物理列一一对应、查询只开放一个过滤算子且不开放排序，
 * 以及<b>DDL 与 Row.SCHEMA 逐列一致</b>（本任务明确要求，且是最容易静默漂移的一处）。</p>
 */
class AdsMeituanOrderDailyMetricRowTest {

    private static final String EVIDENCE_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    private static AdsMeituanOrderDailyMetricRow baseline() {
        return new AdsMeituanOrderDailyMetricRow(
                "task-ads-1", "attempt-ads-1", 1L, 1L,
                "2026-12-23",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 1L, 1L,
                1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                EVIDENCE_DIGEST);
    }

    @Test
    void schemaDeclaresThirteenColumnsWithNoNullableColumn() {
        // 本任务明确：字段清单是 13 列，不是核验报告中的 12 列。DDL 与 Row.SCHEMA 必须一致。
        assertThat(AdsMeituanOrderDailyMetricRow.SCHEMA.columns()).hasSize(13);
        assertThat(AdsMeituanOrderDailyMetricRow.SCHEMA.columnNames()).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation",
                "stat_date", "metric_rule_version",
                "order_count_total", "order_count_business_usable",
                "order_count_not_business_usable", "source_dws_row_count",
                "source_dataset_id", "source_aggregate_rule_version",
                "source_dws_evidence_digest");
        // 零可空列：没有可用输入时任务失败、不产出行，因此全部列恒有值。
        assertThat(AdsMeituanOrderDailyMetricRow.SCHEMA.columns())
                .allMatch(column -> !column.nullable());
        // Claim 四元组必须是 KEY 且顺序在最前，与 ODS/DWD/DIM/DWS 一致。
        assertThat(AdsMeituanOrderDailyMetricRow.SCHEMA.columns().stream()
                .filter(ClaimOutputSchema.Column::key)
                .map(ClaimOutputSchema.Column::name))
                .containsExactly("task_id", "attempt_id", "fencing_token", "claim_generation");
    }

    @Test
    void canonicalBytesAreStableAndDigestIsReproducible() {
        AdsMeituanOrderDailyMetricRow first = baseline();
        AdsMeituanOrderDailyMetricRow second = baseline();
        assertThat(first.canonicalBytes()).isEqualTo(second.canonicalBytes());
        assertThat(first.contentDigest()).isEqualTo(second.contentDigest());
        assertThat(first.contentDigest()).matches("[0-9a-f]{64}");
        // 严格编码入口：字段顺序即 SCHEMA 列顺序，长度前缀编码可手算复现。
        assertThat(first.canonicalBytes()).isEqualTo(ClaimRowCanonicalizer.canonicalBytes(List.of(
                "task-ads-1", "attempt-ads-1", "1", "1",
                "2026-12-23", "meituan-order-ads-daily-metric/v1+Asia/Shanghai",
                "2", "1", "1", "1",
                "dataset.example.dws-meituan-order-status-daily",
                "meituan-order-dws-daily/v1+Asia/Shanghai",
                EVIDENCE_DIGEST)));
    }

    @Test
    void metricRuleVersionEncodesTimezoneAndIsNotTheDwsRuleVersion() {
        // 时区编码进版本号，不新增独立时区列（与 DWS 的同一决策一致）。
        assertThat(AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION)
                .isEqualTo("meituan-order-ads-daily-metric/v1+Asia/Shanghai");
        // 指标规则版本必须与来源汇总规则版本区分：两者变化原因不同，不得复用。
        assertThat(AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION)
                .isNotEqualTo(DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION);
    }

    @Test
    void sourceDatasetIsTheApprovedDwsDataset() {
        assertThat(AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID)
                .isEqualTo(DwsMeituanOrderStatusDailyReadModel.DATASET_ID);
        assertThat(baseline().sourceDatasetId())
                .isEqualTo(DwsMeituanOrderStatusDailyReadModel.DATASET_ID);
    }

    @Test
    void rejectsNegativeCountsAndNonPositiveSourceRowCount() {
        assertThatThrownBy(() -> new AdsMeituanOrderDailyMetricRow(
                "task-ads-1", "attempt-ads-1", 1L, 1L, "2026-12-23",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                -1L, 1L, 1L, 1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION, EVIDENCE_DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_COUNT_NEGATIVE");

        // 没有可用输入时任务失败、不产出行，因此 0 或负数来源行数不可能合法。
        for (long invalid : new long[]{0L, -1L}) {
            assertThatThrownBy(() -> new AdsMeituanOrderDailyMetricRow(
                    "task-ads-1", "attempt-ads-1", 1L, 1L, "2026-12-23",
                    AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                    2L, 1L, 1L, invalid,
                    AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                    DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION, EVIDENCE_DIGEST))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(
                            "ADS_MEITUAN_ORDER_DAILY_METRIC_SOURCE_DWS_ROW_COUNT_INVALID");
        }
    }

    @Test
    void rejectsInvalidStatDate() {
        assertThatThrownBy(() -> rowWithStatDate("2026-1-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_STAT_DATE_INVALID");
        // 格式合法但日历上不存在：必须拒绝，不能只做正则校验。
        assertThatThrownBy(() -> rowWithStatDate("2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_STAT_DATE_INVALID");
    }

    @Test
    void sourceEvidenceDigestMustBeLowercaseSha256Hex() {
        assertThatThrownBy(() -> new AdsMeituanOrderDailyMetricRow(
                "task-ads-1", "attempt-ads-1", 1L, 1L, "2026-12-23",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 1L, 1L, 1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION,
                EVIDENCE_DIGEST.toUpperCase()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(
                        "ADS_MEITUAN_ORDER_DAILY_METRIC_SOURCE_DWS_EVIDENCE_DIGEST_INVALID");
    }

    @Test
    void claimIdentityMustBePositive() {
        assertThatThrownBy(() -> new AdsMeituanOrderDailyMetricRow(
                "task-ads-1", "attempt-ads-1", 0L, 1L, "2026-12-23",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 1L, 1L, 1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION, EVIDENCE_DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADS_MEITUAN_ORDER_DAILY_METRIC_CLAIM_IDENTITY_INVALID");
    }

    @Test
    void invariantsHoldForBaselineAndRejectInconsistentRows() {
        // 1 + 1 = 2：继承 DWS 已批准的可用性口径。
        baseline().requireInvariants();

        AdsMeituanOrderDailyMetricRow broken = new AdsMeituanOrderDailyMetricRow(
                "task-ads-1", "attempt-ads-1", 1L, 1L, "2026-12-23",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 2L, 1L, 1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION, EVIDENCE_DIGEST);
        assertThatThrownBy(broken::requireInvariants)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(
                        "ADS_MEITUAN_ORDER_DAILY_METRIC_BUSINESS_USABLE_INVARIANT_VIOLATED");
    }

    @Test
    void readContractMapsEveryFieldToOnePhysicalColumn() {
        var contract = AdsMeituanOrderDailyMetricReadModel.datasetReadContract();
        var logicalObject = contract.logicalObjects().getFirst();

        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.ads-meituan-order-daily-metric");
        assertThat(contract.status()).isEqualTo(DatasetReadContract.Status.DRAFT);
        assertThat(logicalObject.physicalMapping().physicalObjectName())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.TABLE);
        assertThat(logicalObject.physicalMapping().schemaDigest())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.schemaDigest());
        assertThat(logicalObject.physicalMapping().fieldColumns())
                .hasSize(logicalObject.fields().size());
        assertThat(logicalObject.physicalMapping().fieldColumns().values())
                .allSatisfy(column -> assertThat(AdsMeituanOrderDailyMetricRow.SCHEMA.columnNames())
                        .as("physical column %s must be declared in the row schema", column)
                        .contains(column));
    }

    @Test
    void queryOnlyAllowsExactFilterOnStatDateAndNoSort() {
        var query = AdsMeituanOrderDailyMetricReadModel.queryDefinition();

        assertThat(query.filterTemplates()).hasSize(1);
        assertThat(query.filterTemplates().getFirst().fieldId())
                .isEqualTo(AdsMeituanOrderDailyMetricReadModel.STAT_DATE_FIELD);
        assertThat(query.filterTemplates().getFirst().operator())
                .isEqualTo(QueryCapability.FilterOperator.EQUALS);
        assertThat(query.executionLimits().maxFilterCount()).isEqualTo(1);
        // 不开放排序，也不引入查询层聚合能力。
        assertThat(query.sortTemplates()).isEmpty();
        assertThat(query.executionLimits().maxSortCount()).isZero();

        var capability = AdsMeituanOrderDailyMetricReadModel.datasetReadContract()
                .queryCapabilities().getFirst();
        assertThat(capability.fields().get(AdsMeituanOrderDailyMetricReadModel.STAT_DATE_FIELD)
                .filterOperators()).containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(AdsMeituanOrderDailyMetricReadModel.ORDER_COUNT_TOTAL_FIELD)
                .filterOperators()).isEmpty();
        // 任何字段都不可排序：稳定分页能力尚未实现（ADR-0008）。
        assertThat(capability.fields().values()).allSatisfy(field ->
                assertThat(field.sortable()).isFalse());
    }

    @Test
    void queryDefinitionIsAcceptedByContractValidatorAndProjectsEveryField() {
        DatasetReadContract contract = AdsMeituanOrderDailyMetricReadModel.datasetReadContract();
        QueryDefinition definition = AdsMeituanOrderDailyMetricReadModel.queryDefinition();

        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.contractIdentity()).isEqualTo(contract.identity());
        assertThat(definition.outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition))
                .matches("[0-9a-f]{64}");
    }

    @Test
    void contractDoesNotExposeClaimIdentityOrUnauthorizedBusinessMetrics() {
        var fields = AdsMeituanOrderDailyMetricReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields().stream()
                .map(FieldDefinition::name)
                .toList();
        // Claim 四元组是物理身份，只存在于物理层（与 DWD/DIM/DWS 的对外口径一致）。
        assertThat(fields).doesNotContain(
                "taskId", "attemptId", "fencingToken", "claimGeneration");
        // 禁止自行增加金额、GMV、客单价等未经确认的业务指标。
        assertThat(fields).noneMatch(field -> field.toLowerCase().contains("amount")
                || field.toLowerCase().contains("gmv")
                || field.toLowerCase().contains("revenue"));
        assertThat(fields).doesNotContain("dwdRowCount");
    }

    /**
     * DDL 与 Row.SCHEMA 逐列一致。
     *
     * <p>这是本任务明确要求的断言，也是最容易静默漂移的一处：两处 DDL 文件（compose 与 dev）
     * 必须完全一致，且列名、类型、可空性、KEY 归属与列顺序都要与 {@code SCHEMA} 对齐。</p>
     */
    @Test
    void ddlMatchesRowSchemaColumnByColumnInBothCopies() throws Exception {
        List<String> composeColumns = parseDdlColumns(locate("deploy/compose/doris/ads_meituan_order_daily_metric.sql"));
        List<String> devColumns = parseDdlColumns(locate("deploy/dev/doris-poc-schema.sql"));

        // 两处 DDL 必须完全一致（任务要求）。
        assertThat(devColumns).isEqualTo(composeColumns);

        // DDL 列顺序与名称必须与 Row.SCHEMA 逐列一致。
        List<String> ddlColumnNames = composeColumns.stream()
                .map(column -> column.split("\\|")[0])
                .toList();
        assertThat(ddlColumnNames)
                .containsExactlyElementsOf(AdsMeituanOrderDailyMetricRow.SCHEMA.columnNames());

        // 类型、可空性、KEY 归属必须逐列一致。
        List<String> schemaColumns = AdsMeituanOrderDailyMetricRow.SCHEMA.columns().stream()
                .map(column -> column.name() + "|" + column.dorisType() + "|"
                        + (column.nullable() ? "NULL" : "NOT_NULL") + "|"
                        + (column.key() ? "KEY" : "VALUE"))
                .toList();
        assertThat(composeColumns).containsExactlyElementsOf(schemaColumns);
    }

    @Test
    void bothDdlFilesDeclareTheSameTableAndUseMergeOnWriteUniqueKey() throws Exception {
        String compose = Files.readString(locate("deploy/compose/doris/ads_meituan_order_daily_metric.sql"));
        String dev = Files.readString(locate("deploy/dev/doris-poc-schema.sql"));

        assertThat(compose).contains(
                "CREATE TABLE IF NOT EXISTS data_platform_poc.ads_meituan_order_daily_metric");
        assertThat(dev).contains(
                "CREATE TABLE IF NOT EXISTS data_platform_poc.ads_meituan_order_daily_metric");
        // 不覆盖历史记录依赖 unique-key merge-on-write 与 Claim 四元组唯一键。
        assertThat(compose).contains("\"enable_unique_key_merge_on_write\" = \"true\"");
        assertThat(dev).contains("\"enable_unique_key_merge_on_write\" = \"true\"");
        // 每列与整表都必须有 COMMENT（任务要求「全部提供有实际意义的 COMMENT」）。
        assertThat(compose.split("COMMENT", -1).length - 1).isGreaterThanOrEqualTo(14);
    }

    private static AdsMeituanOrderDailyMetricRow rowWithStatDate(String statDate) {
        return new AdsMeituanOrderDailyMetricRow(
                "task-ads-1", "attempt-ads-1", 1L, 1L, statDate,
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 1L, 1L, 1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION, EVIDENCE_DIGEST);
    }

    /** 从仓库任意层级向上定位文件，避免依赖测试运行目录。 */
    private static Path locate(String relativePath) {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException(relativePath + " not found from " + Path.of("").toAbsolutePath());
    }

    /**
     * 解析 DDL 中 ADS 表的列声明，输出 {@code name|TYPE|NOT_NULL|KEY} 形式。
     *
     * <p>KEY 归属取自紧随其后的 {@code UNIQUE KEY (...)} 块，而不是猜列名 ——
     * 这样即使将来调整唯一键，测试也会真实失败而不是继续通过。</p>
     */
    private static List<String> parseDdlColumns(Path ddlFile) throws Exception {
        String text = Files.readString(ddlFile, StandardCharsets.UTF_8);
        String marker = "CREATE TABLE IF NOT EXISTS data_platform_poc.ads_meituan_order_daily_metric";
        int start = text.indexOf(marker);
        if (start < 0) {
            throw new IllegalStateException("ADS table not declared in " + ddlFile);
        }
        int columnsStart = text.indexOf('(', start);
        int columnsEnd = text.indexOf("\nUNIQUE KEY", columnsStart);
        String body = text.substring(columnsStart + 1, columnsEnd);
        int uniqueKeyEnd = text.indexOf(')', text.indexOf('(', columnsEnd));
        String uniqueKeyBody = text.substring(text.indexOf('(', columnsEnd) + 1, uniqueKeyEnd);

        Set<String> keyColumns = java.util.Arrays.stream(
                        uniqueKeyBody.split("\\s*,\\s*"))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(java.util.stream.Collectors.toSet());

        List<String> parsed = new ArrayList<>();
        for (String line : body.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || ")".equals(trimmed)) {
                continue;
            }
            Matcher matcher = Pattern.compile(
                    "^([a-z0-9_]+)\\s+([A-Z]+(?:\\(\\d+\\))?)\\s+(NOT NULL|NULL)\\b.*$").matcher(trimmed);
            if (!matcher.matches()) {
                throw new IllegalStateException("Unexpected DDL column line: " + trimmed);
            }
            String name = matcher.group(1);
            String type = matcher.group(2);
            boolean nullable = "NULL".equals(matcher.group(3));
            parsed.add(name + "|" + type + "|" + (nullable ? "NULL" : "NOT_NULL") + "|"
                    + (keyColumns.contains(name) ? "KEY" : "VALUE"));
        }
        return List.copyOf(parsed);
    }
}
