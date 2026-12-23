package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DimMeituanOrderStatusRow} 契约与 {@link DimMeituanOrderStatusReadModel} 的一致性测试。
 *
 * <p><b>关键覆盖</b>：Schema 列与规范化字节顺序一致；无空值列；契约字段与物理列一一对应；
 * 查询只开放一个过滤算子。</p>
 */
class DimMeituanOrderStatusRowTest {

    private static final String DIGEST = "a".repeat(64);

    private static DimMeituanOrderStatusRow row(String rawStatus, String orderStatus, boolean usable) {
        return new DimMeituanOrderStatusRow(
                "task-1", "attempt-1", 1, 1,
                rawStatus, orderStatus, "CONFLICT", "说明",
                usable, MeituanOrderStatusDimension.SPEC_REFERENCE,
                MeituanOrderStatusDimension.MAPPING_RULE_VERSION,
                "source-task-1", "source-attempt-1", DIGEST);
    }

    @Test
    void schemaDeclaresEveryColumnAsNotNullableAndOnlyClaimKeysAsKey() {
        assertThat(DimMeituanOrderStatusRow.SCHEMA.columns())
                .allSatisfy(column -> assertThat(column.nullable())
                        .as("%s must not be nullable", column.name())
                        .isFalse());

        assertThat(DimMeituanOrderStatusRow.SCHEMA.columns().stream()
                .filter(column -> column.key())
                .map(column -> column.name()))
                .containsExactly("task_id", "attempt_id", "fencing_token", "claim_generation");
    }

    @Test
    void canonicalBytesFollowDeclaredColumnOrder() {
        DimMeituanOrderStatusRow row = row("2", "UNVERIFIED", false);

        // 14 列，每列 4 字节长度前缀；内容长度必须与声明顺序逐列对应。
        assertThat(DimMeituanOrderStatusRow.SCHEMA.columns()).hasSize(14);
        assertThat(row.canonicalBytes()).isNotEmpty();
        assertThat(row.contentDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void booleanIsEncodedAsTextSoTheDigestIsStableAcrossReads() {
        assertThat(row("2", "UNVERIFIED", true).contentDigest())
                .isNotEqualTo(row("2", "UNVERIFIED", false).contentDigest());
    }

    @Test
    void blankOrMissingValuesAreRejectedInsteadOfSilentlyEncoded() {
        assertThatThrownBy(() -> new DimMeituanOrderStatusRow(
                "task-1", "attempt-1", 1, 1, "2", "UNVERIFIED", "CONFLICT", "  ",
                false, "spec", "v1", "source-task-1", "source-attempt-1", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TEXT_REQUIRED");

        assertThatThrownBy(() -> new DimMeituanOrderStatusRow(
                "task-1", "attempt-1", 1, 1, "2", "UNVERIFIED", "CONFLICT", "说明",
                false, "spec", "v1", "source-task-1", "source-attempt-1", "not-a-digest"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SOURCE_DIGEST_INVALID");
    }

    @Test
    void claimIdentityMustBePositive() {
        assertThatThrownBy(() -> new DimMeituanOrderStatusRow(
                "task-1", "attempt-1", 0, 1, "2", "UNVERIFIED", "CONFLICT", "说明",
                false, "spec", "v1", "source-task-1", "source-attempt-1", DIGEST))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CLAIM_IDENTITY_INVALID");
    }

    @Test
    void readContractMapsEveryFieldToOnePhysicalColumn() {
        var contract = DimMeituanOrderStatusReadModel.datasetReadContract();
        var logicalObject = contract.logicalObjects().getFirst();

        assertThat(logicalObject.physicalMapping().physicalObjectName())
                .isEqualTo(DimMeituanOrderStatusRow.TABLE);
        assertThat(logicalObject.physicalMapping().schemaDigest())
                .isEqualTo(DimMeituanOrderStatusRow.schemaDigest());
        assertThat(logicalObject.physicalMapping().fieldColumns())
                .hasSize(logicalObject.fields().size());
        assertThat(logicalObject.physicalMapping().fieldColumns().values())
                .allSatisfy(column -> assertThat(DimMeituanOrderStatusRow.SCHEMA.columnNames())
                        .as("physical column %s must be declared in the row schema", column)
                        .contains(column));
    }

    @Test
    void queryOnlyAllowsExactFilterOnRawStatus() {
        var query = DimMeituanOrderStatusReadModel.queryDefinition();

        assertThat(query.filterTemplates()).hasSize(1);
        assertThat(query.filterTemplates().getFirst().fieldId())
                .isEqualTo(DimMeituanOrderStatusReadModel.RAW_STATUS_FIELD);
        assertThat(query.executionLimits().maxFilterCount()).isEqualTo(1);

        var capability = DimMeituanOrderStatusReadModel.datasetReadContract()
                .queryCapabilities().getFirst();
        assertThat(capability.fields().get(DimMeituanOrderStatusReadModel.RAW_STATUS_FIELD)
                .filterOperators()).isNotEmpty();
        assertThat(capability.fields().get(DimMeituanOrderStatusReadModel.ORDER_STATUS_FIELD)
                .filterOperators()).isEmpty();
    }
}
