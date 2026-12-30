package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 不连接 Doris 或 MySQL。验证 LOCAL_FILE 与 DORIS Reader 在 Spring 中的注册与路由。
 */
class PhysicalReaderRoutingSpringConfigurationTest {

    private static final String FICTIONAL_POC_URL =
            "jdbc:mysql://doris-assembly.invalid:9030/data_platform_poc";

    @TempDir
    private Path localFileRoot;

    private ApplicationContextRunner dualReaderRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(
                        DorisDataSourceConfiguration.class,
                        ReaderAssemblyConfiguration.class)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/data_service_assembly_marker",
                        "spring.datasource.username=data_service_app",
                        "spring.datasource.password=metadata-secret",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + FICTIONAL_POC_URL,
                        "platform.doris.datasource.username=doris-assembly",
                        "platform.doris.datasource.password=",
                        "platform.data-service.local-file-reader-enabled=true",
                        "platform.data-service.local-file-root=" + localFileRoot.toAbsolutePath(),
                        "platform.data-service.storage-profiles[0].storage-engine=LOCAL_FILE",
                        "platform.data-service.storage-profiles[0].storage-profile-id=local-worker-output-v1",
                        "platform.data-service.storage-profiles[1].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[1].storage-profile-id=doris-poc-events-v1",
                        "platform.data-service.storage-profiles[2].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[2].storage-profile-id=doris-ods-order-poc-v1",
                        "platform.data-service.storage-profiles[3].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[3].storage-profile-id=doris-ods-payment-poc-v1",
                        "platform.data-service.storage-profiles[4].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[4].storage-profile-id=doris-example-meituan-order-v1",
                        "platform.data-service.storage-profiles[5].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[5].storage-profile-id=doris-example-meituan-refund-v1",
                        "platform.data-service.storage-profiles[6].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[6].storage-profile-id=doris-example-meituan-delivery-v1",
                        "platform.data-service.storage-profiles[7].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[7].storage-profile-id=doris-example-meituan-meal-v1",
                        "platform.data-service.storage-profiles[8].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[8].storage-profile-id=doris-example-taobao-shangou-order-v1",
                        "platform.data-service.storage-profiles[14].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[14].storage-profile-id=doris-example-taobao-order-detail-query-v1",
                        "platform.data-service.storage-profiles[15].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[15].storage-profile-id=doris-example-taobao-refund-food-query-v1",
                        "platform.data-service.storage-profiles[9].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[9].storage-profile-id=doris-example-fuiou-order-push-v1",
                        "platform.data-service.storage-profiles[10].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[10].storage-profile-id=doris-example-jd-new-order-v1",
                        "platform.data-service.storage-profiles[11].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[11].storage-profile-id=doris-example-fuiou-payment-push-v1",
                        "platform.data-service.storage-profiles[12].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[12].storage-profile-id=doris-example-dwd-fuiou-payment-source-v1",
                        "platform.data-service.storage-profiles[13].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[13].storage-profile-id=doris-example-dwd-fuiou-refund-source-v1",
                        "platform.data-service.storage-profiles[16].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[16].storage-profile-id=doris-example-dwd-taobao-shangou-order-header-v1",
                        "platform.data-service.storage-profiles[17].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[17].storage-profile-id=doris-example-dwd-taobao-shangou-order-item-v1",
                        "platform.data-service.storage-profiles[18].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[18].storage-profile-id=doris-example-jd-order-detail-query-v1",
                        "platform.data-service.storage-profiles[19].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[19].storage-profile-id=doris-example-dwd-jd-waimai-order-header-v1",
                        "platform.data-service.storage-profiles[20].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[20].storage-profile-id=doris-example-dwd-fuiou-candidate-order-header-v1");
    }

    @Test
    void disabledDorisRegistersOnlyLocalFileReader() {
        new ApplicationContextRunner()
                .withUserConfiguration(ReaderAssemblyConfiguration.class)
                .withPropertyValues(
                        "platform.doris.enabled=false",
                        "platform.data-service.local-file-reader-enabled=true",
                        "platform.data-service.local-file-root=" + localFileRoot.toAbsolutePath(),
                        "platform.data-service.storage-profiles[0].storage-engine=LOCAL_FILE",
                        "platform.data-service.storage-profiles[0].storage-profile-id=local-worker-output-v1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(DorisPhysicalReader.class);
                    assertThat(context).doesNotHaveBean("dorisDataSource");
                    assertThat(context.getBeansOfType(RoutedPhysicalReader.class)).hasSize(1);
                    assertThat(context.getBean(RoutedPhysicalReader.class))
                            .isInstanceOf(LocalFilePhysicalReader.class);
                });
    }

    @Test
    void registersLocalFileAndDorisReadersAndRoutesByProfile() {
        dualReaderRunner().run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(RoutedPhysicalReader.class)).hasSize(21);

            LocalFilePhysicalReader localReader = context.getBean(LocalFilePhysicalReader.class);
            DorisPhysicalReader dorisReader = context.getBean(DorisPhysicalReader.class);
            DorisOdsOrderPhysicalReader odsOrderReader = context.getBean(DorisOdsOrderPhysicalReader.class);
            DorisOdsPaymentPhysicalReader odsPaymentReader =
                    context.getBean(DorisOdsPaymentPhysicalReader.class);
            DorisMeituanOrderPhysicalReader meituanOrderReader =
                    context.getBean(DorisMeituanOrderPhysicalReader.class);
            DorisMeituanRefundPhysicalReader meituanRefundReader =
                    context.getBean(DorisMeituanRefundPhysicalReader.class);
            DorisMeituanDeliveryPhysicalReader meituanDeliveryReader =
                    context.getBean(DorisMeituanDeliveryPhysicalReader.class);
            DorisMeituanMealPhysicalReader meituanMealReader =
                    context.getBean(DorisMeituanMealPhysicalReader.class);
            DorisTaobaoShangouOrderPhysicalReader taobaoReader =
                    context.getBean(DorisTaobaoShangouOrderPhysicalReader.class);
            DorisTaobaoOrderDetailQueryPhysicalReader taobaoQueryReader =
                    context.getBean(DorisTaobaoOrderDetailQueryPhysicalReader.class);
            DorisTaobaoRefundFoodQueryPhysicalReader taobaoRefundQueryReader =
                    context.getBean(DorisTaobaoRefundFoodQueryPhysicalReader.class);
            DorisFuiouOrderPushPhysicalReader fuiouReader =
                    context.getBean(DorisFuiouOrderPushPhysicalReader.class);
            DorisJdNewOrderPhysicalReader jdReader =
                    context.getBean(DorisJdNewOrderPhysicalReader.class);
            DorisFuiouPaymentPushPhysicalReader fuiouPaymentReader =
                    context.getBean(DorisFuiouPaymentPushPhysicalReader.class);
            DorisDwdFuiouPaymentSourcePhysicalReader paymentSourceReader =
                    context.getBean(DorisDwdFuiouPaymentSourcePhysicalReader.class);
            DorisDwdFuiouRefundSourcePhysicalReader refundSourceReader =
                    context.getBean(DorisDwdFuiouRefundSourcePhysicalReader.class);
            DorisDwdTaobaoShangouOrderHeaderPhysicalReader taobaoHeaderReader =
                    context.getBean(DorisDwdTaobaoShangouOrderHeaderPhysicalReader.class);
            DorisDwdTaobaoShangouOrderItemPhysicalReader taobaoItemReader =
                    context.getBean(DorisDwdTaobaoShangouOrderItemPhysicalReader.class);
            DorisJdOrderDetailQueryPhysicalReader jdQueryReader =
                    context.getBean(DorisJdOrderDetailQueryPhysicalReader.class);
            DorisDwdJdWaimaiOrderHeaderPhysicalReader jdHeaderReader =
                    context.getBean(DorisDwdJdWaimaiOrderHeaderPhysicalReader.class);
            DorisDwdFuiouCandidateOrderHeaderPhysicalReader fuiouHeaderReader =
                    context.getBean(DorisDwdFuiouCandidateOrderHeaderPhysicalReader.class);
            HikariDataSource dorisPool = context.getBean("dorisDataSource", HikariDataSource.class);
            assertThat(ReflectionTestUtils.getField(dorisReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(odsOrderReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(odsPaymentReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(meituanOrderReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(meituanRefundReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(meituanDeliveryReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(meituanMealReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(taobaoReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(taobaoQueryReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(taobaoRefundQueryReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(fuiouReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(jdReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(fuiouPaymentReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(paymentSourceReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(refundSourceReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(taobaoHeaderReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(taobaoItemReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(jdQueryReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(jdHeaderReader, "dataSource")).isSameAs(dorisPool);
            assertThat(ReflectionTestUtils.getField(fuiouHeaderReader, "dataSource")).isSameAs(dorisPool);

            PhysicalReaderRegistry registry = context.getBean(PhysicalReaderRegistry.class);
            assertThat(registry.resolve(plan(member("LOCAL_FILE", "local-worker-output-v1"))))
                    .isSameAs(localReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-poc-events-v1"))))
                    .isSameAs(dorisReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-ods-order-poc-v1"))))
                    .isSameAs(odsOrderReader);
            // 支付观察使用独立 Profile，必须路由到自己的 Reader，不能复用 ODS Order Reader。
            assertThat(registry.resolve(plan(member("DORIS", "doris-ods-payment-poc-v1"))))
                    .isSameAs(odsPaymentReader);
            // 美团订单示例使用独立 Profile，必须路由到自己的 Reader。
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-meituan-order-v1"))))
                    .isSameAs(meituanOrderReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-meituan-refund-v1"))))
                    .isSameAs(meituanRefundReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-meituan-delivery-v1"))))
                    .isSameAs(meituanDeliveryReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-meituan-meal-v1"))))
                    .isSameAs(meituanMealReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-taobao-shangou-order-v1"))))
                    .isSameAs(taobaoReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-taobao-order-detail-query-v1"))))
                    .isSameAs(taobaoQueryReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-taobao-refund-food-query-v1"))))
                    .isSameAs(taobaoRefundQueryReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-fuiou-order-push-v1"))))
                    .isSameAs(fuiouReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-jd-new-order-v1"))))
                    .isSameAs(jdReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-fuiou-payment-push-v1"))))
                    .isSameAs(fuiouPaymentReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-dwd-fuiou-payment-source-v1"))))
                    .isSameAs(paymentSourceReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-dwd-fuiou-refund-source-v1"))))
                    .isSameAs(refundSourceReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-dwd-taobao-shangou-order-header-v1"))))
                    .isSameAs(taobaoHeaderReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-dwd-taobao-shangou-order-item-v1"))))
                    .isSameAs(taobaoItemReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-jd-order-detail-query-v1"))))
                    .isSameAs(jdQueryReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-dwd-jd-waimai-order-header-v1"))))
                    .isSameAs(jdHeaderReader);
            assertThat(registry.resolve(plan(member("DORIS", "doris-example-dwd-fuiou-candidate-order-header-v1"))))
                    .isSameAs(fuiouHeaderReader);

            context.close();
            assertThat(dorisPool.isClosed()).isTrue();
        });
    }

    @Test
    void failsWhenDorisReaderIsActiveWithoutAllowListedProfile() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withUserConfiguration(
                        DorisDataSourceConfiguration.class,
                        ReaderAssemblyConfiguration.class)
                .withPropertyValues(
                        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/data_service_assembly_marker",
                        "spring.datasource.username=data_service_app",
                        "spring.datasource.password=metadata-secret",
                        "spring.datasource.hikari.initialization-fail-timeout=-1",
                        "platform.doris.enabled=true",
                        "platform.doris.datasource.url=" + FICTIONAL_POC_URL,
                        "platform.doris.datasource.username=doris-assembly",
                        "platform.doris.datasource.password=",
                        "platform.data-service.local-file-reader-enabled=true",
                        "platform.data-service.local-file-root=" + localFileRoot.toAbsolutePath(),
                        "platform.data-service.storage-profiles[0].storage-engine=LOCAL_FILE",
                        "platform.data-service.storage-profiles[0].storage-profile-id=local-worker-output-v1")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("undeclared Storage Profile");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageProfileProperties.class)
    @Import({PhysicalReaderRegistry.class, LocalFilePhysicalReader.class,
            DorisPhysicalReader.class, DorisOdsOrderPhysicalReader.class,
            DorisOdsPaymentPhysicalReader.class, DorisMeituanOrderPhysicalReader.class,
            DorisMeituanRefundPhysicalReader.class,
            DorisMeituanDeliveryPhysicalReader.class,
            DorisMeituanMealPhysicalReader.class,
            DorisTaobaoShangouOrderPhysicalReader.class,
            DorisTaobaoOrderDetailQueryPhysicalReader.class,
            DorisTaobaoRefundFoodQueryPhysicalReader.class,
            DorisFuiouOrderPushPhysicalReader.class,
            DorisJdNewOrderPhysicalReader.class,
            DorisFuiouPaymentPushPhysicalReader.class,
            DorisDwdFuiouPaymentSourcePhysicalReader.class,
            DorisDwdFuiouRefundSourcePhysicalReader.class,
            DorisDwdTaobaoShangouOrderHeaderPhysicalReader.class,
            DorisDwdTaobaoShangouOrderItemPhysicalReader.class,
            DorisJdOrderDetailQueryPhysicalReader.class,
            DorisDwdJdWaimaiOrderHeaderPhysicalReader.class,
            DorisDwdFuiouCandidateOrderHeaderPhysicalReader.class})
    static class ReaderAssemblyConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    private static QueryPlanner.PhysicalMember member(String engine, String profile) {
        return new QueryPlanner.PhysicalMember("part", "TABLE", "ignored://locator", "v1",
                "a".repeat(64), null, 0L, 0L, engine, profile);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember... members) {
        return new QueryPlanner.LogicalQueryPlan("query", "v1", "dataset", "version", "publication",
                1, "manifest-1", "a".repeat(64), "1",
                new DatasetReadContractIdentity("dataset", "dataset-read", "v1", "schema-v1", "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 2, 2),
                "orders", "orders_table", List.of(members),
                List.of(new QueryPlanner.FieldBinding("field.id", "id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }
}