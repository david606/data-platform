package com.mtx.dataplatform.workerruntime.doris;

import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import com.mtx.dataplatform.workerruntime.execution.ods.FuiouPaymentOdsRowSource;
import com.mtx.dataplatform.workerruntime.execution.ods.MeituanOrderOdsRowSource;
import com.mtx.dataplatform.workerruntime.execution.ods.OdsRowReader;
import com.mtx.dataplatform.workerruntime.execution.ods.OdsRowTableSource;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.util.List;

/**
 * 只在 Doris 已启用时注册平台通用物理写入端口，并收集业务输出类型 Writer。
 *
 * <p>所有 Writer 共用既有 {@code dorisDataSource}，不创建第二套连接池。</p>
 *
 * <p>新增输出类型的标准做法：实现 {@link ClaimOutputTypeWriter} 及其物理写入端口，
 * 并将二者声明为 {@code @Component}。本配置按类型自动收集，不再逐个声明业务 Writer Bean。
 * {@code WorkerOutputTypeRegistry} 继续负责唯一性检查与失败关闭。</p>
 *
 * <p>切片测试只导入本配置时，通过限定扫描收集 {@code execution.output} 包中的
 * {@code @Component} Writer；排除 {@code @Repository}，避免把输出登记仓储一并拉进
 * 不包含 MySQL 事务设施的上下文。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
@ComponentScan(
        basePackages = "com.mtx.dataplatform.workerruntime.execution.output",
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = Component.class),
        excludeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = Repository.class))
public class DorisWorkerOutputConfiguration {

    @Bean
    public DorisWorkerOutputWriter dorisWorkerOutputWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisWorkerOutputWriter(dorisDataSource);
    }

    @Bean
    public MeituanOrderOdsRowSource meituanOrderOdsRowSource() {
        return new MeituanOrderOdsRowSource();
    }

    @Bean
    public FuiouPaymentOdsRowSource fuiouPaymentOdsRowSource() {
        return new FuiouPaymentOdsRowSource();
    }

    /**
     * ODS 单行读取器（E3-01）。供 DWD 转换读取 ODS 一行。
     *
     * <p>共用同一个 {@code dorisDataSource}，不创建第二套连接池。只读，不写任何表。
     * 列集由注入的 {@link OdsRowTableSource} 提供；重复表名在 Reader 构造时失败关闭。</p>
     */
    @Bean
    public OdsRowReader odsRowReader(
            @Qualifier("dorisDataSource") DataSource dorisDataSource,
            List<OdsRowTableSource> sources
    ) {
        return new OdsRowReader(dorisDataSource, sources);
    }

    /**
     * 订单每日汇总的只读领域服务（E5-01-03 / E5-04）。
     *
     * <p>只读，不写任何表。共用同一个 {@code dorisDataSource}，不创建第二套连接池。
     * 放在本配置中是因为它同样只在 Doris 启用时才有意义（需要真实 DWD 表）。</p>
     *
     * <p><b>输入边界（E5-04）</b>：本 Bean 是 {@link PublishedDwdOrderDailySource} ——
     * 只从 DWD <b>已发布 Manifest 成员</b>读取，并核验 schema/content 摘要。
     * 这里<b>不再</b>装配任何能扫描 {@code dwd_meituan_order} 整表的聚合读法，
     * 因此正常执行路径上不存在绕过发布边界的输入通道。</p>
     */
    @Bean
    public com.mtx.dataplatform.workerruntime.execution.dws.PublishedDwdOrderDailySource
            publishedDwdOrderDailySource(
                    @Qualifier("dorisDataSource") DataSource dorisDataSource,
                    PublishedDatasetVersionClient publishedDatasetVersionClient
            ) {
        return new com.mtx.dataplatform.workerruntime.execution.dws.PublishedDwdOrderDailySource(
                dorisDataSource, publishedDatasetVersionClient);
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

    @Bean
    public com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouPaymentLookup
            publishedFuiouPaymentLookup(
                    @Qualifier("dorisDataSource") DataSource dorisDataSource,
                    PublishedDatasetVersionClient publishedDatasetVersionClient
            ) {
        return new com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouPaymentLookup(
                dorisDataSource, publishedDatasetVersionClient);
    }

    @Bean
    public com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup
            publishedTaobaoShangouOdsLookup(
                    @Qualifier("dorisDataSource") DataSource dorisDataSource,
                    PublishedDatasetVersionClient publishedDatasetVersionClient
            ) {
        return new com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup(
                dorisDataSource, publishedDatasetVersionClient);
    }

    @Bean
    public com.mtx.dataplatform.workerruntime.execution.jd.PublishedJdWaimaiOdsLookup
            publishedJdWaimaiOdsLookup(
                    @Qualifier("dorisDataSource") DataSource dorisDataSource,
                    PublishedDatasetVersionClient publishedDatasetVersionClient
            ) {
        return new com.mtx.dataplatform.workerruntime.execution.jd.PublishedJdWaimaiOdsLookup(
                dorisDataSource, publishedDatasetVersionClient);
    }

    @Bean
    public com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup
            publishedFuiouOrderLookup(
                    @Qualifier("dorisDataSource") DataSource dorisDataSource,
                    PublishedDatasetVersionClient publishedDatasetVersionClient
            ) {
        return new com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup(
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
