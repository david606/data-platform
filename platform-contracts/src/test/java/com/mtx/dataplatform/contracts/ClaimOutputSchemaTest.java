package com.mtx.dataplatform.contracts;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证输出类型声明的结构与摘要口径。
 *
 * <p>重点保护一条硬约束：{@code schemaDescriptor} 与 {@code columns} 是同一份事实的两种视图，
 * 二者不一致时必须立即失败，而不是等到写入端与验证端摘要不一致时才发现。</p>
 */
class ClaimOutputSchemaTest {

    private static final ClaimOutputSchema SAMPLE = new ClaimOutputSchema(
            "SAMPLE_V1",
            "sample_poc",
            "sample-poc",
            "doris-sample-poc-v1",
            String.join("\n",
                    "sample_poc/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "amount|DECIMAL(18,2)|NOT_NULL|VALUE",
                    "note|VARCHAR(64)|NULL|VALUE"),
            java.util.List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("amount", "DECIMAL(18,2)", false, false),
                    new ClaimOutputSchema.Column("note", "VARCHAR(64)", false, true)));

    @Test
    void shouldDeriveSchemaDigestFromDescriptorOnly() {
        String expected = sha256Hex(SAMPLE.schemaDescriptor());

        assertThat(SAMPLE.schemaDigest()).isEqualTo(expected);
        assertThat(SAMPLE.schemaDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void shouldPreserveDeclaredColumnOrder() {
        assertThat(SAMPLE.columnNames()).containsExactly("task_id", "amount", "note");
    }

    @Test
    void shouldExposeCharacterLengthOnlyForCharacterTypes() {
        assertThat(SAMPLE.maxCharacterLength("task_id")).isEqualTo(128);
        assertThat(SAMPLE.maxCharacterLength("note")).isEqualTo(64);
        assertThat(SAMPLE.maxCharacterLength("amount")).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void shouldRejectColumnThatDescriptorDoesNotDescribe() {
        assertThatThrownBy(() -> new ClaimOutputSchema(
                "SAMPLE_V1",
                "sample_poc",
                "sample-poc",
                "doris-sample-poc-v1",
                String.join("\n", "sample_poc/v1", "task_id|VARCHAR(128)|NOT_NULL|KEY"),
                java.util.List.of(
                        new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                        new ClaimOutputSchema.Column("amount", "DECIMAL(18,2)", false, false))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not describe column amount");
    }

    @Test
    void shouldRejectDuplicateColumnNames() {
        assertThatThrownBy(() -> new ClaimOutputSchema(
                "SAMPLE_V1",
                "sample_poc",
                "sample-poc",
                "doris-sample-poc-v1",
                String.join("\n", "sample_poc/v1", "task_id|VARCHAR(128)|NOT_NULL|KEY"),
                java.util.List.of(
                        new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                        new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate claim output column");
    }

    @Test
    void shouldRejectUnsafeTableNameBecauseSqlIdentifiersMustStayControlled() {
        assertThatThrownBy(() -> new ClaimOutputSchema(
                "SAMPLE_V1",
                "sample_poc; DROP TABLE x",
                "sample-poc",
                "doris-sample-poc-v1",
                "sample_poc/v1\ntask_id|VARCHAR(128)|NOT_NULL|KEY",
                java.util.List.of(new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("table");
    }

    @Test
    void shouldRejectLowercaseOutputType() {
        assertThatThrownBy(() -> new ClaimOutputSchema(
                "sample_v1",
                "sample_poc",
                "sample-poc",
                "doris-sample-poc-v1",
                "sample_poc/v1\ntask_id|VARCHAR(128)|NOT_NULL|KEY",
                java.util.List.of(new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("outputType");
    }

    private static String sha256Hex(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
