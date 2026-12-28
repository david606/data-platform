package com.mtx.dataplatform.workerruntime.doris;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import com.mtx.dataplatform.workerruntime.execution.output.AdsMeituanOrderDailyMetricOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DimMeituanOrderStatusOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisAdsMeituanOrderDailyMetricWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisDimMeituanOrderStatusWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisDwdMeituanOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisDwsMeituanOrderStatusDailyWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanDeliveryWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanMealWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisMeituanRefundWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisFuiouOrderPushWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisTaobaoShangouOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsPaymentWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DwdMeituanOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DwsMeituanOrderStatusDailyOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanDeliveryOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanMealOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsMeituanRefundOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsFuiouOrderPushOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsTaobaoShangouOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsOrderOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.OdsPaymentOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.List;

/**
 * 只在 Doris 已启用时注册物理写入端口与已支持的输出类型 Writer。
 *
 * <p>所有 Writer 共用既有 {@code dorisDataSource}，不创建第二套连接池。</p>
 *
 * <p>新增输出类型的标准做法：在本包（或业务扩展包）新增一个 {@link ClaimOutputTypeWriter} 实现
 * 并注册为 Bean。{@code WorkerOutputTypeRegistry} 会自动收集，无需修改本类以外的任何平台代码。
 * 若新类型需要新的物理写入端口，在这里补充对应 Bean 即可，仍然不需要改适配器。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public class DorisWorkerOutputConfiguration {

    @Bean
    public DorisWorkerOutputWriter dorisWorkerOutputWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisWorkerOutputWriter(dorisDataSource);
    }

    @Bean
    public DorisOdsOrderWriter dorisOdsOrderWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisOdsOrderWriter(dorisDataSource);
    }

    @Bean
    public DorisOdsPaymentWriter dorisOdsPaymentWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisOdsPaymentWriter(dorisDataSource);
    }

    @Bean
    public DorisMeituanOrderWriter dorisMeituanOrderWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisMeituanOrderWriter(dorisDataSource);
    }

    /** DWD 美团订单写入器（E3-01）。共用同一个 dorisDataSource，不创建第二套连接池。 */
    @Bean
    public DorisDwdMeituanOrderWriter dorisDwdMeituanOrderWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisDwdMeituanOrderWriter(dorisDataSource);
    }

    /**
     * ODS 单行读取器（E3-01）。供 DWD 转换读取 ODS 一行。
     *
     * <p>共用同一个 {@code dorisDataSource}，不创建第二套连接池。只读，不写任何表。</p>
     */
    @Bean
    public com.mtx.dataplatform.workerruntime.execution.ods.OdsRowReader odsRowReader(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new com.mtx.dataplatform.workerruntime.execution.ods.OdsRowReader(dorisDataSource);
    }

    /**
     * ODS Order POC V1 输出类型。
     *
     * <p>SQL、列顺序与摘要口径由 {@link DorisOdsOrderWriter} 与
     * {@code OdsOrderPocRow.SCHEMA} 固定，本 Bean 只负责把该类型接入通用注册表。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsOrderOutputTypeWriter(
            DorisOdsOrderWriter dorisOdsOrderWriter
    ) {
        // 解析使用本类型自己的默认 ObjectMapper：输出正文格式由 contracts 固定，
        // 不依赖宿主应用可能被改写的全局 Jackson 配置。
        return new OdsOrderOutputTypeWriter(dorisOdsOrderWriter, new ObjectMapper());
    }

    /**
     * ODS 支付观察 POC 输出类型。
     *
     * <p>与 ODS Order 完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 新增业务输出类型的标准做法与此相同——新增实现 + 在此注册 Bean，不需要修改适配器。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsPaymentOutputTypeWriter(
            DorisOdsPaymentWriter dorisOdsPaymentWriter
    ) {
        return new OdsPaymentOutputTypeWriter(dorisOdsPaymentWriter, new ObjectMapper());
    }

    /**
     * 美团订单 ODS 示例输出类型（Developer Edition example）。
     *
     * <p>与两个 POC 输出类型完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 这是仓库内第一个声明可空列的输出类型；可空声明来自
     * {@code OdsMeituanOrderRow.NULLABLE_COLUMNS}，因此适配器会走可空解析入口。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsMeituanOrderOutputTypeWriter(
            DorisMeituanOrderWriter dorisMeituanOrderWriter
    ) {
        return new OdsMeituanOrderOutputTypeWriter(dorisMeituanOrderWriter, new ObjectMapper());
    }

    @Bean
    public DorisMeituanRefundWriter dorisMeituanRefundWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisMeituanRefundWriter(dorisDataSource);
    }

    /**
     * 美团代运营部分退款 ODS 观察输出类型。
     *
     * <p>与订单 ODS 完全隔离：独立输出类型、独立物理表、独立 Storage Profile。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsMeituanRefundOutputTypeWriter(
            DorisMeituanRefundWriter dorisMeituanRefundWriter
    ) {
        return new OdsMeituanRefundOutputTypeWriter(dorisMeituanRefundWriter, new ObjectMapper());
    }

    @Bean
    public DorisMeituanDeliveryWriter dorisMeituanDeliveryWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisMeituanDeliveryWriter(dorisDataSource);
    }

    /**
     * 美团非接单配送 ODS 观察输出类型。
     *
     * <p>与订单 / 退款 ODS 完全隔离：独立输出类型、独立物理表、独立 Storage Profile。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsMeituanDeliveryOutputTypeWriter(
            DorisMeituanDeliveryWriter dorisMeituanDeliveryWriter
    ) {
        return new OdsMeituanDeliveryOutputTypeWriter(dorisMeituanDeliveryWriter, new ObjectMapper());
    }

    @Bean
    public DorisMeituanMealWriter dorisMeituanMealWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisMeituanMealWriter(dorisDataSource);
    }

    /**
     * 美团出餐 ODS 观察输出类型。
     *
     * <p>与订单 / 退款 / 配送 ODS 完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 855 与 969 共用本类型，但分别保存为独立观察行。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsMeituanMealOutputTypeWriter(
            DorisMeituanMealWriter dorisMeituanMealWriter
    ) {
        return new OdsMeituanMealOutputTypeWriter(dorisMeituanMealWriter, new ObjectMapper());
    }

    @Bean
    public DorisTaobaoShangouOrderWriter dorisTaobaoShangouOrderWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisTaobaoShangouOrderWriter(dorisDataSource);
    }

    /**
     * 淘宝闪购 217 ODS 观察输出类型。
     *
     * <p>与美团各 ODS 完全隔离：独立输出类型、独立物理表、独立 Storage Profile。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsTaobaoShangouOrderOutputTypeWriter(
            DorisTaobaoShangouOrderWriter dorisTaobaoShangouOrderWriter
    ) {
        return new OdsTaobaoShangouOrderOutputTypeWriter(dorisTaobaoShangouOrderWriter, new ObjectMapper());
    }

    @Bean
    public DorisFuiouOrderPushWriter dorisFuiouOrderPushWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisFuiouOrderPushWriter(dorisDataSource);
    }

    /**
     * 富友订单推送 ODS 观察输出类型。
     *
     * <p>与美团、淘宝各 ODS 完全隔离：独立输出类型、独立物理表、独立 Storage Profile。</p>
     */
    @Bean
    public ClaimOutputTypeWriter odsFuiouOrderPushOutputTypeWriter(
            DorisFuiouOrderPushWriter dorisFuiouOrderPushWriter
    ) {
        return new OdsFuiouOrderPushOutputTypeWriter(dorisFuiouOrderPushWriter, new ObjectMapper());
    }

    /**
     * 美团订单 DWD 输出类型（E3-01）。
     *
     * <p>与 ODS 输出类型完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 同样声明可空列，因此走可空解析入口。</p>
     */
    @Bean
    public ClaimOutputTypeWriter dwdMeituanOrderOutputTypeWriter(
            DorisDwdMeituanOrderWriter dorisDwdMeituanOrderWriter
    ) {
        return new DwdMeituanOrderOutputTypeWriter(dorisDwdMeituanOrderWriter, new ObjectMapper());
    }

    /** DIM 美团订单状态维度写入器（E4-01）。共用同一个 dorisDataSource，不创建第二套连接池。 */
    @Bean
    public DorisDimMeituanOrderStatusWriter dorisDimMeituanOrderStatusWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisDimMeituanOrderStatusWriter(dorisDataSource);
    }

    /**
     * 美团订单状态维度输出类型（E4-01）。
     *
     * <p>与 ODS / DWD 输出类型完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 本类型没有可空列，因此走严格解析入口。</p>
     */
    @Bean
    public ClaimOutputTypeWriter dimMeituanOrderStatusOutputTypeWriter(
            DorisDimMeituanOrderStatusWriter dorisDimMeituanOrderStatusWriter
    ) {
        return new DimMeituanOrderStatusOutputTypeWriter(
                dorisDimMeituanOrderStatusWriter, new ObjectMapper());
    }

    /** 订单 DWS 写入器（E5-01-03）。共用同一个 dorisDataSource，不创建第二套连接池。 */
    @Bean
    public DorisDwsMeituanOrderStatusDailyWriter dorisDwsMeituanOrderStatusDailyWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisDwsMeituanOrderStatusDailyWriter(dorisDataSource);
    }

    /**
     * 订单 DWS 输出类型（E5-01-03）。
     *
     * <p>与 ODS / DWD / DIM 输出类型完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 本类型同样没有可空列（零贡献行直接失败，不产出行），因此走严格解析入口。</p>
     */
    @Bean
    public ClaimOutputTypeWriter dwsMeituanOrderStatusDailyOutputTypeWriter(
            DorisDwsMeituanOrderStatusDailyWriter dorisDwsMeituanOrderStatusDailyWriter
    ) {
        return new DwsMeituanOrderStatusDailyOutputTypeWriter(
                dorisDwsMeituanOrderStatusDailyWriter, new ObjectMapper());
    }

    /**
     * 订单每日汇总的只读领域服务（E5-01-03）。
     *
     * <p>只读，不写任何表。共用同一个 {@code dorisDataSource}，不创建第二套连接池。
     * 放在本配置中是因为它同样只在 Doris 启用时才有意义（需要真实 DWD 表）。</p>
     */
    @Bean
    public com.mtx.dataplatform.workerruntime.execution.dws.DwdOrderDailyAggregateSource
            dwdOrderDailyAggregateSource(@Qualifier("dorisDataSource") DataSource dorisDataSource) {
        return new com.mtx.dataplatform.workerruntime.execution.dws.DwdOrderDailyAggregateSource(
                dorisDataSource);
    }

    /**
     * 美团订单日订单量 ADS 指标写入器（P1-A3）。共用同一个 dorisDataSource，不创建第二套连接池。
     *
     * <p>与 DWS 写入器并列，物理表独立；{@code insert} 只做精确插入，不覆盖历史记录。</p>
     */
    @Bean
    public DorisAdsMeituanOrderDailyMetricWriter dorisAdsMeituanOrderDailyMetricWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisAdsMeituanOrderDailyMetricWriter(dorisDataSource);
    }

    /**
     * 美团订单日订单量 ADS 指标输出类型（P1-A3）。
     *
     * <p>与 ODS / DWD / DIM / DWS 输出类型完全隔离：独立输出类型、独立物理表、独立 Storage Profile。
     * 本类型没有可空列（无可用输入时任务失败、不产出行），因此走严格解析入口。</p>
     */
    @Bean
    public ClaimOutputTypeWriter adsMeituanOrderDailyMetricOutputTypeWriter(
            DorisAdsMeituanOrderDailyMetricWriter dorisAdsMeituanOrderDailyMetricWriter
    ) {
        return new AdsMeituanOrderDailyMetricOutputTypeWriter(
                dorisAdsMeituanOrderDailyMetricWriter, new ObjectMapper());
    }

    /**
     * ADS 指标的只读取数服务（P1-A3）。
     *
     * <p>只读，不写任何表。共用同一个 {@code dorisDataSource}，不创建第二套连接池。
     * 它通过 {@link PublishedDatasetVersionClient} 只消费<b>已发布</b>的 DWS Manifest 成员，
     * 不扫描 DWS 整张物理表 —— 见该类注释的「读取边界」。</p>
     */
    @Bean
    public com.mtx.dataplatform.workerruntime.execution.ads.AdsPublishedDwsOrderDailySource
            adsPublishedDwsOrderDailySource(
                    @Qualifier("dorisDataSource") DataSource dorisDataSource,
                    PublishedDatasetVersionClient publishedDatasetVersionClient
            ) {
        return new com.mtx.dataplatform.workerruntime.execution.ads.AdsPublishedDwsOrderDailySource(
                dorisDataSource, publishedDatasetVersionClient);
    }

    /**
     * 输出类型注册表：收集本容器内全部 {@link ClaimOutputTypeWriter} Bean。
     *
     * <p>注册为显式 Bean 而非组件扫描，确保「启用 Doris 才有 Writer」的装配边界一致，
     * 也让只导入本配置的上下文测试得到与生产相同的分派行为。</p>
     */
    @Bean
    public WorkerOutputTypeRegistry workerOutputTypeRegistry(List<ClaimOutputTypeWriter> writers) {
        return new WorkerOutputTypeRegistry(writers);
    }
}