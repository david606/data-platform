package com.mtx.dataplatform.ingestion.source.meituan;

import java.util.Locale;

/**
 * 美团回调类型识别与「来源 → 平台事件族 / sourceId」的选择。
 *
 * <p><b>为什么必须按回调路径区分</b>：官方把每类推送配置成<b>不同的回调 URL</b>
 * （「代运营订单确认完成取消回调URL」/「代运营订单配送回调URL」/「出餐考核消息推送URL」/
 * 「订单出餐完成回调URL」），路径本身就是权威的类型标识。仅靠字段推断会与
 * {@code 441} 和 {@code 172} 这类字段名相似但语义不同的报文混淆。</p>
 *
 * <p><b>sourceId 与 taskType 的关系（平台硬约束）</b>：Task Control 只按 {@code sourceId}
 * 精确路由到一个 {@code taskType}，{@code business_event_type} 入库但不参与路由。
 * 本类不修改任何路由语义，只负责选出正确的 sourceId。</p>
 *
 * <p><b>当前接入范围</b>：订单状态 441（{@code sourceId=meituan-waimai-order}）、
 * 非接单配送 440（独立 {@code sourceId=meituan-waimai-delivery}）、出餐 855 / 969
 * （独立 {@code sourceId=meituan-waimai-meal}，观察级 ODS），以及代运营部分退款
 * {@code refund} 路径（独立 {@code sourceId=meituan-waimai-refund}，仅已有样本的
 * {@code part} / {@code agree}）。未出现在样本中的退款形态（{@code reject} /
 * {@code cancelRefund} / 全额退款 / 接单 205）明确拒绝，不会被伪装成已支持的业务。</p>
 *
 * <p><b>支付观察为何没有独立 sourceId</b>：官方没有独立支付回调（{@code NOT_AVAILABLE}），
 * 支付观察信息只能来自订单报文（{@code poiReceiveDetail.onlinePayment} 等）。
 * 一条订单回调若同时产出 ORDER 与 PAYMENT 两条 Ingestion 记录，会破坏「一次回调 = 一条
 * 原始证据」的幂等语义，因此本阶段只产出 ORDER 记录，支付观察字段随订单报文一起保留，
 * 由后续 ODS 阶段消费。该限制必须在验收报告中如实说明。</p>
 */
public enum MeituanNotifyType {

    /** 非接单订单状态 441。 */
    ORDER_STATUS("441", "order-status", MeituanSource.ORDER),
    /**
     * 非接单配送状态 440。
     *
     * <p>独立 sourceId，才能路由到独立 taskType，避免进入订单 Executor 后必然失败。</p>
     */
    DELIVERY_STATUS("440", "delivery-status", MeituanSource.DELIVERY),
    /**
     * 出餐考核 855。
     *
     * <p>独立 sourceId，才能路由到独立出餐 taskType，避免进入订单 Executor 后必然失败。</p>
     */
    MEAL_ASSESSMENT("855", "meal-assessment", MeituanSource.MEAL),
    /**
     * 出餐完成 969。
     *
     * <p>与 855 共用出餐 sourceId / taskType，但必须分别保存为独立观察记录。</p>
     */
    MEAL_DONE("969", "meal-done", MeituanSource.MEAL),
    /**
     * 代运营部分退款回调。
     *
     * <p>路径段 {@code refund} 是本工程的回调入口标识，不是官方 205 必接接口的已证实样本。
     * 官方编号不写入 {@code officialCode}，以免把代运营样本伪装成接单 205。</p>
     */
    PARTIAL_REFUND("refund", "refund", MeituanSource.REFUND);

    private final String officialCode;
    private final String pathSegment;
    private final MeituanSource source;

    MeituanNotifyType(String officialCode, String pathSegment, MeituanSource source) {
        this.officialCode = officialCode;
        this.pathSegment = pathSegment;
        this.source = source;
    }

    /** 官方文档编号，用于原始证据表与日志。 */
    public String officialCode() {
        return officialCode;
    }

    /** 回调 URL 的路径段。 */
    public String pathSegment() {
        return pathSegment;
    }

    public MeituanSource source() {
        return source;
    }

    /** 路径段 → 回调类型。未知路径明确失败，不做模糊匹配。 */
    public static MeituanNotifyType fromPathSegment(String segment) {
        if (segment == null || segment.isBlank()) {
            throw new MeituanProtocolException("MEITUAN_CALLBACK_PATH_UNSUPPORTED");
        }
        String normalized = segment.trim().toLowerCase(Locale.ROOT);
        for (MeituanNotifyType type : values()) {
            if (type.pathSegment.equals(normalized)) {
                return type;
            }
        }
        throw new MeituanProtocolException("MEITUAN_CALLBACK_PATH_UNSUPPORTED");
    }

    /**
     * 按回调类型校验必要字段，并识别「字段形态属于另一套协议」的情况。
     *
     * <p>典型场景：接单必接的 {@code 172}（已支付订单）使用蛇形字段
     * （{@code pay_type}、{@code original_price}、{@code detail}），与非接单 {@code 441}
     * （{@code payType}、{@code originalPrice}、{@code wmAppOrderFoods}）不同。
     * 仓库没有 172 的真实样本，因此本适配器<b>不实现</b> 172，而是明确报「变体未支持」，
     * 绝不静默成功。</p>
     */
    public void requireFields(MeituanFormDecoder.DecodedForm form) {
        switch (this) {
            case ORDER_STATUS -> {
                rejectAcceptedOrderVariant(form);
                requirePresent(form, "order_id");
                requirePresent(form, "app_id");
                requirePresent(form, "app_poi_code");
                requirePresent(form, "status");
                requirePresent(form, "payType");
                requirePresent(form, "total");
                requirePresent(form, "originalPrice");
                requirePresent(form, "shippingFee");
                requirePresent(form, "ctime");
                requirePresent(form, "timestamp");
                requireInteger(form, "status");
                requireInteger(form, "payType");
                requireDecimal(form, "total");
                requireDecimal(form, "originalPrice");
                requireDecimal(form, "shippingFee");
                requireEpochSecond(form, "ctime");
                requireEpochSecond(form, "timestamp");
            }
            case DELIVERY_STATUS -> {
                requirePresent(form, "order_id");
                requirePresent(form, "app_id");
                requirePresent(form, "app_poi_code");
                requirePresent(form, "logistics_status");
                requirePresent(form, "time");
                requirePresent(form, "timestamp");
                requireInteger(form, "logistics_status");
                requireEpochSecond(form, "time");
                requireEpochSecond(form, "timestamp");
            }
            case MEAL_ASSESSMENT -> {
                requirePresent(form, "order_id");
                requirePresent(form, "app_id");
                requirePresent(form, "app_poi_code");
                requirePresent(form, "food_done_status");
                requirePresent(form, "on_time_status");
                requirePresent(form, "timestamp");
                requireInteger(form, "food_done_status");
                requireInteger(form, "on_time_status");
                requireEpochSecond(form, "timestamp");
            }
            case MEAL_DONE -> {
                requirePresent(form, "order_id");
                requirePresent(form, "app_id");
                requirePresent(form, "app_poi_code");
                requirePresent(form, "source");
                requirePresent(form, "wm_order_id_view");
                requirePresent(form, "timestamp");
                requireEpochSecond(form, "timestamp");
            }
            case PARTIAL_REFUND -> {
                requirePresent(form, "refund_id");
                requirePresent(form, "order_id");
                requirePresent(form, "app_id");
                requirePresent(form, "app_poi_code");
                requirePresent(form, "notify_type");
                requireSupportedRefundNotifyType(form);
                requirePresent(form, "res_type");
                requireInteger(form, "res_type");
                requirePresent(form, "money");
                requireRefundMoney(form);
                requirePresent(form, "ctime");
                requirePresent(form, "timestamp");
                requireEpochSecond(form, "ctime");
                requireEpochSecond(form, "timestamp");
            }
        }
    }

    /**
     * 首期只接受样本已证实的 {@code part} / {@code agree}。
     *
     * <p>{@code reject}、{@code cancelRefund} 以及其它取值属于未知退款形态，必须明确失败，
     * 不得映射成同意或到账。</p>
     */
    private static void requireSupportedRefundNotifyType(MeituanFormDecoder.DecodedForm form) {
        String notifyType = form.text("notify_type");
        if (!"part".equals(notifyType) && !"agree".equals(notifyType)) {
            throw new MeituanProtocolException("MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");
        }
    }

    /**
     * {@code money} 字段必须出现；空串表示来源未提供金额，留给 ODS 落 NULL。
     * 非空值必须是十进制金额文本，拒绝在这里补 0。
     */
    private static void requireRefundMoney(MeituanFormDecoder.DecodedForm form) {
        String value = form.text("money");
        if (value == null) {
            throw new MeituanProtocolException("MEITUAN_FIELD_MISSING:money");
        }
        if (value.isBlank()) {
            return;
        }
        requireDecimal(form, "money");
    }

    /**
     * 识别并拒绝接单必接 {@code 172} 的字段形态。
     *
     * <p>判定依据是官方字段名差异，不是猜测：441 用 {@code payType}/{@code poiReceiveDetail}，
     * 172 用 {@code pay_type}/{@code poi_receive_detail}。两者同时出现说明配置把接单回调
     * 打到了非接单地址，必须显式失败。</p>
     */
    private static void rejectAcceptedOrderVariant(MeituanFormDecoder.DecodedForm form) {
        if (form.contains("pay_type") || form.contains("poi_receive_detail") || form.contains("original_price")) {
            throw new MeituanProtocolException("MEITUAN_CALLBACK_VARIANT_UNSUPPORTED");
        }
    }

    private static void requirePresent(MeituanFormDecoder.DecodedForm form, String name) {
        if (!form.contains(name)) {
            throw new MeituanProtocolException("MEITUAN_FIELD_MISSING:" + name);
        }
    }

    private static void requireInteger(MeituanFormDecoder.DecodedForm form, String name) {
        String value = form.text(name);
        if (value == null || !value.trim().matches("-?[0-9]{1,18}")) {
            throw new MeituanProtocolException("MEITUAN_FIELD_TYPE_MISMATCH:" + name);
        }
    }

    private static void requireDecimal(MeituanFormDecoder.DecodedForm form, String name) {
        String value = form.text(name);
        if (value == null || !value.trim().matches("-?[0-9]{1,16}(\\.[0-9]{1,6})?")) {
            throw new MeituanProtocolException("MEITUAN_FIELD_TYPE_MISMATCH:" + name);
        }
    }

    private static void requireEpochSecond(MeituanFormDecoder.DecodedForm form, String name) {
        String value = form.text(name);
        if (value == null || !value.trim().matches("[0-9]{1,12}")) {
            throw new MeituanProtocolException("MEITUAN_FIELD_TYPE_MISMATCH:" + name);
        }
    }

    /** 平台来源族：决定 sourceId 与 business_event_type。 */
    public enum MeituanSource {

        /**
         * 订单族：441。
         *
         * <p>平台 {@code BusinessEventType} 只有 ORDER / PAYMENT / REFUND 三种
         * （且有数据库 CHECK 约束），本阶段不扩展该枚举。</p>
         */
        ORDER("meituan-waimai-order", "ORDER"),
        /**
         * 非接单配送 440。独立 sourceId，才能路由到独立 taskType。
         *
         * <p>业务事件类型仍是 {@code ORDER}：配送是订单履约观察，不是支付或退款，
         * 也不得为此扩展公共事件类型枚举。</p>
         */
        DELIVERY("meituan-waimai-delivery", "ORDER"),
        /**
         * 出餐 855 / 969。独立 sourceId，才能路由到独立 taskType。
         *
         * <p>业务事件类型仍是 {@code ORDER}：出餐是订单履约观察，不是支付或退款，
         * 也不得为此扩展公共事件类型枚举。855 与 969 共用本 sourceId，
         * 幂等键靠官方编号区分，不得合并为同一业务状态。</p>
         */
        MEAL("meituan-waimai-meal", "ORDER"),
        /**
         * 退款族：代运营部分退款。独立 sourceId，才能路由到独立 taskType。
         *
         * <p>{@code agree} 只表示来源同意，业务事件类型仍是 {@code REFUND}，
         * 不得改写成支付或到账事件。</p>
         */
        REFUND("meituan-waimai-refund", "REFUND");

        private final String sourceId;
        private final String businessEventType;

        MeituanSource(String sourceId, String businessEventType) {
            this.sourceId = sourceId;
            this.businessEventType = businessEventType;
        }

        public String sourceId() {
            return sourceId;
        }

        public String businessEventType() {
            return businessEventType;
        }
    }
}
