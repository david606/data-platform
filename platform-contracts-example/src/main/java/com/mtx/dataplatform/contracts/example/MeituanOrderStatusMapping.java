package com.mtx.dataplatform.contracts.example;

import java.util.Map;

/**
 * 美团订单 {@code status} 原文 → 标准化状态的映射，以及每个结论的证据等级。
 *
 * <p><b>证据来源</b>：{@code docs/investigation/developer-edition/DE-EXAMPLE-P1-specification.md} §7.3
 * 与 {@code docs/integration/meituan-waimai-payload-analysis.md} §5。本类<b>不自行解释</b>任何
 * 官方未列出的取值。</p>
 *
 * <table border="1">
 *   <caption>映射与证据</caption>
 *   <tr><th>原值</th><th>官方 441 文字</th><th>标准值</th><th>证据等级</th></tr>
 *   <tr><td>4</td><td>商家已接单</td><td>{@code ACCEPTED}</td><td>{@code VERIFIED_OFFICIAL}</td></tr>
 *   <tr><td>8</td><td>已完成</td><td>{@code COMPLETED}</td><td>{@code VERIFIED_OFFICIAL}</td></tr>
 *   <tr><td>9</td><td>已取消</td><td>{@code CANCELLED}</td><td>{@code VERIFIED_OFFICIAL}</td></tr>
 *   <tr><td>2</td><td><b>未列出</b>（与官方文字冲突）</td><td>{@code UNVERIFIED}</td><td>{@code CONFLICT}</td></tr>
 *   <tr><td>其他</td><td>—</td><td>{@code UNKNOWN}</td><td>{@code UNKNOWN}</td></tr>
 * </table>
 *
 * <p><b>为什么 {@code status=2} 映射为 {@code UNVERIFIED} 而不是 {@code PENDING_ACCEPTANCE}</b>：
 * 规格 §7.3 明确记录「{@code status=2} 与官方 441 文字冲突」，并说明「本规格不自行解释该语义」。
 * 把 {@code 2} 写成 {@code PENDING_ACCEPTANCE} 会把一个<b>未经验证的推断</b>固化成业务事实，
 * 下游据此判断「待接单」将无法与真实语义区分。因此这里保留 {@code UNVERIFIED}，
 * 并在 {@code status_mapping_evidence} 列同时记录 {@code CONFLICT}，使调用方知道该值不可直接用于业务决策。</p>
 *
 * <p><b>当前真实 ODS 数据的状况</b>：dev 环境两条真实 ODS 记录的 {@code raw_status} 均为 {@code 2}，
 * 因此 DWD 的 {@code order_status} 会是 {@code UNVERIFIED}。这是<b>正确行为</b>，
 * 不是缺陷 —— 它如实反映了「该状态值的业务语义尚未确认」。</p>
 */
public final class MeituanOrderStatusMapping {

    /** 官方 441 文字明确列出、可直接采用的映射。 */
    private static final Map<String, String> OFFICIAL = Map.of(
            "4", "ACCEPTED",
            "8", "COMPLETED",
            "9", "CANCELLED");

    /** 与官方文字冲突、不得自行解释的原值。 */
    private static final Map<String, String> CONFLICTING = Map.of(
            "2", "UNVERIFIED");

    public static final String EVIDENCE_VERIFIED_OFFICIAL = "VERIFIED_OFFICIAL";
    public static final String EVIDENCE_CONFLICT = "CONFLICT";
    public static final String EVIDENCE_UNKNOWN = "UNKNOWN";

    public static final String STATUS_UNKNOWN = "UNKNOWN";

    private MeituanOrderStatusMapping() {
    }

    /** 一次映射的结果：标准化状态 + 证据等级。 */
    public record Mapped(String orderStatus, String evidence) {
    }

    /**
     * 映射一个 {@code raw_status}。
     *
     * @param rawStatus 来源 {@code status} 原文，不得为空
     * @return 标准化状态与证据等级；未知取值返回 {@code UNKNOWN} / {@code UNKNOWN}
     */
    public static Mapped map(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            throw new IllegalArgumentException("MEITUAN_ORDER_RAW_STATUS_REQUIRED");
        }
        String normalized = rawStatus.trim();
        String official = OFFICIAL.get(normalized);
        if (official != null) {
            return new Mapped(official, EVIDENCE_VERIFIED_OFFICIAL);
        }
        String conflicting = CONFLICTING.get(normalized);
        if (conflicting != null) {
            return new Mapped(conflicting, EVIDENCE_CONFLICT);
        }
        return new Mapped(STATUS_UNKNOWN, EVIDENCE_UNKNOWN);
    }
}
