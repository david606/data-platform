package com.mtx.dataplatform.taskcontrol.ingestion;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 锁定 {@link IngestionSourceRouteContract} 的格式口径。
 *
 * <p>这些断言验证的是「真实解析行为」，不是字符串常量本身：
 * pipelineId 走 {@link java.util.UUID#fromString} 的真实解析路径，
 * 因此「去掉连字符」「带花括号」「位数不足」等形态会被实际拒绝，
 * 而不是靠比对常量文本假装通过。</p>
 */
class IngestionSourceRouteContractTest {

    private static final String CANONICAL_LOWER = "3f2b1c9e-1111-2222-3333-444455556666";

    @Test
    void acceptsCanonicalLowercaseUuid() {
        assertThat(IngestionSourceRouteContract.isPipelineId(CANONICAL_LOWER)).isTrue();
    }

    @Test
    void acceptsUppercaseBecauseUuidParsingIsCaseInsensitive() {
        // 既有行为：大小写不敏感。本契约不收紧它，只把它固定下来以免无意改变。
        assertThat(IngestionSourceRouteContract.isPipelineId(CANONICAL_LOWER.toUpperCase())).isTrue();
    }

    @Test
    void rejectsNonUuidText() {
        assertThat(IngestionSourceRouteContract.isPipelineId("not-a-uuid")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId("cie2e")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId("")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId(null)).isFalse();
    }

    @Test
    void rejectsUuidShapesThatUuidParsingWouldSilentlyAccept() {
        // 这几种都能被宽松解析接受，但不是规范 8-4-4-4-12 形态，必须拒绝而不是静默修正。
        assertThat(IngestionSourceRouteContract.isPipelineId("3f2b1c9e111122223333444455556666"))
                .as("无连字符形态").isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId("3f2b1c9e-1111-2222-3333-44445555666"))
                .as("少一位").isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId("{" + CANONICAL_LOWER + "}"))
                .as("带花括号").isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId(" " + CANONICAL_LOWER))
                .as("前导空格").isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineId(CANONICAL_LOWER + "\n"))
                .as("尾随换行").isFalse();
    }

    @Test
    void pipelineVersionRequiresExplicitVForm() {
        assertThat(IngestionSourceRouteContract.isPipelineVersion("v1")).isTrue();
        assertThat(IngestionSourceRouteContract.isPipelineVersion("v42")).isTrue();
        assertThat(IngestionSourceRouteContract.isPipelineVersion("1")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineVersion("v0")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineVersion("V1")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineVersion(" v1")).isFalse();
        assertThat(IngestionSourceRouteContract.isPipelineVersion(null)).isFalse();
    }

    @Test
    void taskTypeFollowsTheRegisteredExecutorAlphabet() {
        assertThat(IngestionSourceRouteContract.isTaskType("PIPELINE_EXECUTION")).isTrue();
        assertThat(IngestionSourceRouteContract.isTaskType("PAYMENT_OBSERVATION")).isTrue();
        assertThat(IngestionSourceRouteContract.isTaskType("bad task type")).isFalse();
        assertThat(IngestionSourceRouteContract.isTaskType("x".repeat(65))).isFalse();
        assertThat(IngestionSourceRouteContract.isTaskType(null)).isFalse();
    }

    @Test
    void sourceIdAllowsDotAndColonButNotSpaces() {
        assertThat(IngestionSourceRouteContract.isSourceId("cie2e")).isTrue();
        assertThat(IngestionSourceRouteContract.isSourceId("e2e.payment")).isTrue();
        assertThat(IngestionSourceRouteContract.isSourceId("e2e:payment")).isTrue();
        assertThat(IngestionSourceRouteContract.isSourceId("e2e payment")).isFalse();
        assertThat(IngestionSourceRouteContract.isSourceId("")).isFalse();
    }

    @Test
    void placeholderMeansEveryFieldIsBlank() {
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(
                new IngestionSourceRoutes.Route("", "", ""))).isTrue();
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(
                new IngestionSourceRoutes.Route(null, null, null))).isTrue();
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(
                new IngestionSourceRoutes.Route("  ", "  ", "  "))).isTrue();
    }

    @Test
    void partiallyConfiguredRouteIsNotAPlaceholder() {
        // 只配了一半是真实配置错误，必须继续失败关闭，不能被当成「未配置」放过。
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(
                new IngestionSourceRoutes.Route(CANONICAL_LOWER, "", ""))).isFalse();
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(
                new IngestionSourceRoutes.Route("", "v1", ""))).isFalse();
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(
                new IngestionSourceRoutes.Route("", "", "PIPELINE_EXECUTION"))).isFalse();
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(null)).isFalse();
    }

    @Test
    void startupAndRuntimeValidationShareOneContract() {
        // 启动期 validate 与运行期 requireRoute 都走本契约，因此对同一组输入必须给出同一结论。
        IngestionSourceRoutes.Route valid =
                new IngestionSourceRoutes.Route(CANONICAL_LOWER, "v1", "PIPELINE_EXECUTION");
        assertThat(IngestionSourceRouteValidator.validate("cie2e", valid)).isNull();
        assertThat(IngestionSourceRouteContract.isPipelineId(valid.pipelineId())).isTrue();

        IngestionSourceRoutes.Route invalid =
                new IngestionSourceRoutes.Route("cie2e", "v1", "PIPELINE_EXECUTION");
        assertThat(IngestionSourceRouteValidator.validate("cie2e", invalid))
                .isEqualTo("pipelineId must be a canonical UUID");
        assertThat(IngestionSourceRouteContract.isPipelineId(invalid.pipelineId())).isFalse();
    }
}
