package com.mtx.dataplatform.contracts.example;

/**
 * 美团订单状态码的维度语义：标准化状态、证据等级、中文说明、是否可用于业务决策。
 *
 * <p><b>为什么单独成类而不是散落在 Executor 里</b>：这些文字与判定是<b>规则</b>，不是某个转换实现的细节。
 * DIM 表、契约、测试和文档必须引用同一份事实，否则「状态说明」会在多处漂移。</p>
 *
 * <p><b>不重新实现状态映射</b>：{@code order_status} 与 {@code status_mapping_evidence} 一律委托
 * {@link MeituanOrderStatusMapping#map(String)}，因此 DIM 与 DWD 对同一 {@code raw_status}
 * 必然得到同一结论。本类只补充「说明文字」和「可用性派生」，不改变映射本身。</p>
 *
 * <p><b>说明文字的证据纪律</b>：</p>
 * <ul>
 *   <li>官方 441 文字明确列出的取值，说明直接使用官方文字；</li>
 *   <li>{@code status=2} 与官方文字冲突，说明必须写明「未列出且语义冲突，未确认」，
 *       <b>不得</b>写成「待接单」等业务推断；</li>
 *   <li>其他取值说明「官方文字未列出，语义未知」，不做猜测。</li>
 * </ul>
 *
 * <p><b>{@code business_usable} 的含义（易误解）</b>：它只表示<b>该状态码的语义是否已确认</b>，
 * 由证据等级派生（{@code VERIFIED_OFFICIAL} → {@code true}）。它<b>不表示</b>订单当前处于什么状态，
 * 也不表示订单是否有效。下游不得把它当作订单业务状态使用。</p>
 */
public final class MeituanOrderStatusDimension {

    /** 映射规则的权威出处，写入 {@code spec_reference} 列。 */
    public static final String SPEC_REFERENCE = "DE-EXAMPLE-P1-specification.md §7.3";

    /** 映射规则版本。规则内容变化时必须提升，便于下游识别历史行使用的规则版本。 */
    public static final String MAPPING_RULE_VERSION = "meituan-order-status/v1";

    private static final String DESC_ACCEPTED = "商家已接单（官方 441 文字明确列出）";
    private static final String DESC_COMPLETED = "已完成（官方 441 文字明确列出）";
    private static final String DESC_CANCELLED = "已取消（官方 441 文字明确列出）";
    private static final String DESC_CONFLICT =
            "官方 441 文字未列出该取值，且与官方文字冲突；业务语义未确认，不得据此判断订单状态";
    private static final String DESC_UNKNOWN = "官方 441 文字未列出该取值，业务语义未知，不得据此判断订单状态";

    private MeituanOrderStatusDimension() {
    }

    /**
     * 一次维度推导的结果。
     *
     * @param rawStatus             来源状态原文（业务键）
     * @param orderStatus           标准化状态
     * @param statusMappingEvidence 证据等级
     * @param statusDescription     中文说明
     * @param businessUsable        该状态码语义是否已确认
     */
    public record Dimension(
            String rawStatus,
            String orderStatus,
            String statusMappingEvidence,
            String statusDescription,
            boolean businessUsable
    ) {
    }

    /**
     * 由 {@code raw_status} 推导完整的维度语义。
     *
     * @param rawStatus 来源 {@code status} 原文，不得为空
     * @throws IllegalArgumentException 原文为空
     */
    public static Dimension describe(String rawStatus) {
        MeituanOrderStatusMapping.Mapped mapped = MeituanOrderStatusMapping.map(rawStatus);
        String trimmed = rawStatus.trim();
        return new Dimension(
                trimmed,
                mapped.orderStatus(),
                mapped.evidence(),
                descriptionOf(mapped),
                isBusinessUsable(mapped.evidence()));
    }

    /**
     * 证据等级 → 是否可用于业务决策。
     *
     * <p>只有 {@code VERIFIED_OFFICIAL} 为 {@code true}；{@code CONFLICT} 与 {@code UNKNOWN}
     * 都是 {@code false}。这是刻意的失败关闭：语义未确认时不允许下游当作业务事实。</p>
     */
    public static boolean isBusinessUsable(String evidence) {
        return MeituanOrderStatusMapping.EVIDENCE_VERIFIED_OFFICIAL.equals(evidence);
    }

    private static String descriptionOf(MeituanOrderStatusMapping.Mapped mapped) {
        if (MeituanOrderStatusMapping.EVIDENCE_CONFLICT.equals(mapped.evidence())) {
            return DESC_CONFLICT;
        }
        if (MeituanOrderStatusMapping.EVIDENCE_UNKNOWN.equals(mapped.evidence())) {
            return DESC_UNKNOWN;
        }
        return switch (mapped.orderStatus()) {
            case "ACCEPTED" -> DESC_ACCEPTED;
            case "COMPLETED" -> DESC_COMPLETED;
            case "CANCELLED" -> DESC_CANCELLED;
            // 官方证据等级下出现未预期的标准值：说明映射表与说明文字已漂移，必须失败关闭。
            default -> throw new IllegalStateException(
                    "MEITUAN_ORDER_STATUS_DESCRIPTION_UNDEFINED:" + mapped.orderStatus());
        };
    }
}
