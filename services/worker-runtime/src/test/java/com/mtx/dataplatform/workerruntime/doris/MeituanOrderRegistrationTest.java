package com.mtx.dataplatform.workerruntime.doris;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdJdWaimaiOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ads.PublishedDatasetVersionClient;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanDeliveryExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanMealExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanOrderExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.MeituanRefundExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.FuiouOrderPushExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.FuiouPaymentPushExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.FuiouPaymentSourceFactExecutor;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouPaymentLookup;
import com.mtx.dataplatform.workerruntime.execution.executor.JdNewOrderExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.JdWaimaiOrderDetailQueryExecutor;
import com.mtx.dataplatform.workerruntime.execution.jd.JdOrderQueryClient;
import com.mtx.dataplatform.workerruntime.execution.executor.TaobaoShangouOrderDetailQueryExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.TaobaoShangouOrderExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.TaobaoShangouRefundFoodQueryExecutor;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoOrderQueryClient;
import com.mtx.dataplatform.workerruntime.execution.executor.OrderWorkerExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.PaymentObservationExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutorRegistry;
import com.mtx.dataplatform.workerruntime.execution.output.WorkerOutputTypeRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 验证美团、淘宝、富友输出类型与 Executor 在真实装配下的注册结果。
 *
 * <p>不连接 Doris：只启动配置类并检查注册表内容，因此不会创建连接池或访问数据库。
 * 业务 Writer 由 {@code @Component} 自动收集，不再依赖平台配置类逐个 {@code @Bean}。</p>
 *
 * <p>覆盖两条「失败关闭」契约：</p>
 * <ol>
 *   <li>每个 Storage Profile 只能由一个输出类型拥有（否则 Reader 无法区分物理表）；</li>
 *   <li>每个 taskType 只能由一个 Executor 拥有（否则分派不确定）。</li>
 * </ol>
 */
class MeituanOrderRegistrationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DorisDataSourceConfiguration.class, DorisWorkerOutputConfiguration.class)
            .withBean(PublishedDatasetVersionClient.class, () -> mock(PublishedDatasetVersionClient.class))
            .withPropertyValues(
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/worker_runtime_marker",
                    "spring.datasource.username=worker_runtime_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1",
                    "platform.doris.enabled=true",
                    "platform.doris.datasource.url=jdbc:mysql://doris.invalid:9030/data_platform_poc",
                    "platform.doris.datasource.username=root",
                    "platform.doris.datasource.password=");

    @Test
    void registersMeituanOrderOutputTypeAlongsideExistingPocTypes() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            WorkerOutputTypeRegistry registry = context.getBean(WorkerOutputTypeRegistry.class);

            assertThat(registry.outputTypes()).contains(
                    "ODS_ORDER_POC_V1",
                    "ODS_PAYMENT_OBSERVATION_POC_V1",
                    OdsMeituanOrderRow.OUTPUT_TYPE,
                    OdsMeituanRefundRow.OUTPUT_TYPE,
                    OdsMeituanDeliveryRow.OUTPUT_TYPE,
                    OdsMeituanMealRow.OUTPUT_TYPE,
                    DwdMeituanOrderRow.OUTPUT_TYPE,
                    DimMeituanOrderStatusRow.OUTPUT_TYPE,
                    DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE,
                    AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE,
                    OdsTaobaoShangouOrderRow.OUTPUT_TYPE,
                    OdsTaobaoOrderDetailQueryRow.OUTPUT_TYPE,
                    OdsTaobaoRefundFoodQueryRow.OUTPUT_TYPE,
                    DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE,
                    OdsFuiouOrderPushRow.OUTPUT_TYPE,
                    DwdFuiouCandidateOrderHeaderRow.OUTPUT_TYPE,
                    OdsFuiouPaymentPushRow.OUTPUT_TYPE,
                    DwdFuiouPaymentSourceRow.OUTPUT_TYPE,
                    DwdFuiouRefundSourceRow.OUTPUT_TYPE,
                    OdsJdNewOrderRow.OUTPUT_TYPE,
                    OdsJdOrderDetailQueryRow.OUTPUT_TYPE,
                    DwdJdWaimaiOrderHeaderRow.OUTPUT_TYPE);

            ClaimOutputTypeWriter meituan = registry.resolve(OdsMeituanOrderRow.OUTPUT_TYPE);
            // 可空声明必须经注册表可读，否则适配器会退回严格入口。
            assertThat(meituan.nullableColumns()).isEqualTo(OdsMeituanOrderRow.NULLABLE_COLUMNS);
            assertThat(meituan.schema().storageProfileId()).isEqualTo("doris-example-meituan-order-v1");
            assertThat(meituan.schema().table()).isEqualTo("ods_meituan_order");

            // 两条 POC 输出类型不得被改动：它们仍声明零可空列。
            assertThat(registry.resolve("ODS_ORDER_POC_V1").nullableColumns()).isEmpty();
            ClaimOutputTypeWriter refund = registry.resolve(OdsMeituanRefundRow.OUTPUT_TYPE);
            assertThat(refund.nullableColumns()).isEqualTo(OdsMeituanRefundRow.NULLABLE_COLUMNS);
            assertThat(refund.schema().storageProfileId()).isEqualTo("doris-example-meituan-refund-v1");
            assertThat(refund.schema().table()).isEqualTo("ods_meituan_refund");
            assertThat(refund.schema().storageProfileId())
                    .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter delivery = registry.resolve(OdsMeituanDeliveryRow.OUTPUT_TYPE);
            assertThat(delivery.nullableColumns()).isEqualTo(OdsMeituanDeliveryRow.NULLABLE_COLUMNS);
            assertThat(delivery.schema().storageProfileId()).isEqualTo("doris-example-meituan-delivery-v1");
            assertThat(delivery.schema().table()).isEqualTo("ods_meituan_delivery");
            assertThat(delivery.schema().storageProfileId())
                    .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID)
                    .isNotEqualTo(OdsMeituanRefundRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter meal = registry.resolve(OdsMeituanMealRow.OUTPUT_TYPE);
            assertThat(meal.nullableColumns()).isEqualTo(OdsMeituanMealRow.NULLABLE_COLUMNS);
            assertThat(meal.schema().storageProfileId()).isEqualTo("doris-example-meituan-meal-v1");
            assertThat(meal.schema().table()).isEqualTo("ods_meituan_meal");
            assertThat(meal.schema().storageProfileId())
                    .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID)
                    .isNotEqualTo(OdsMeituanDeliveryRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter dwd = registry.resolve(DwdMeituanOrderRow.OUTPUT_TYPE);
            assertThat(dwd.schema().table()).isEqualTo("dwd_meituan_order");
            ClaimOutputTypeWriter dim = registry.resolve(DimMeituanOrderStatusRow.OUTPUT_TYPE);
            assertThat(dim.schema().table()).isEqualTo("dim_meituan_order_status");
            ClaimOutputTypeWriter dws = registry.resolve(DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE);
            assertThat(dws.schema().table()).isEqualTo("dws_meituan_order_status_daily");
            ClaimOutputTypeWriter ads = registry.resolve(AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE);
            assertThat(ads.schema().table()).isEqualTo("ads_meituan_order_daily_metric");
            ClaimOutputTypeWriter taobao = registry.resolve(OdsTaobaoShangouOrderRow.OUTPUT_TYPE);
            assertThat(taobao.nullableColumns()).isEqualTo(OdsTaobaoShangouOrderRow.NULLABLE_COLUMNS);
            assertThat(taobao.schema().storageProfileId()).isEqualTo("doris-example-taobao-shangou-order-v1");
            assertThat(taobao.schema().table()).isEqualTo("ods_taobao_shangou_order");
            ClaimOutputTypeWriter taobaoQuery = registry.resolve(OdsTaobaoOrderDetailQueryRow.OUTPUT_TYPE);
            assertThat(taobaoQuery.schema().table()).isEqualTo("ods_taobao_order_detail_query");
            assertThat(taobaoQuery.schema().storageProfileId())
                    .isEqualTo("doris-example-taobao-order-detail-query-v1")
                    .isNotEqualTo(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter taobaoRefundQuery = registry.resolve(OdsTaobaoRefundFoodQueryRow.OUTPUT_TYPE);
            assertThat(taobaoRefundQuery.schema().table()).isEqualTo("ods_taobao_refund_food_query");
            ClaimOutputTypeWriter taobaoItems = registry.resolve(DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE);
            assertThat(taobaoItems.schema().table()).isEqualTo("dwd_taobao_shangou_order_item");
            assertThat(taobaoItems.schema().storageProfileId())
                    .isEqualTo("doris-example-dwd-taobao-shangou-order-item-v1");
            assertThat(taobaoRefundQuery.schema().storageProfileId())
                    .isEqualTo("doris-example-taobao-refund-food-query-v1")
                    .isNotEqualTo(OdsTaobaoOrderDetailQueryRow.STORAGE_PROFILE_ID);
            assertThat(taobao.schema().storageProfileId())
                    .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID)
                    .isNotEqualTo(OdsMeituanMealRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter fuiou = registry.resolve(OdsFuiouOrderPushRow.OUTPUT_TYPE);
            assertThat(fuiou.nullableColumns()).isEqualTo(OdsFuiouOrderPushRow.NULLABLE_COLUMNS);
            assertThat(fuiou.schema().storageProfileId()).isEqualTo("doris-example-fuiou-order-push-v1");
            assertThat(fuiou.schema().table()).isEqualTo("ods_fuiou_order_push");
            assertThat(fuiou.schema().storageProfileId())
                    .isNotEqualTo(OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID)
                    .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter fuiouPayment = registry.resolve(OdsFuiouPaymentPushRow.OUTPUT_TYPE);
            assertThat(fuiouPayment.nullableColumns()).isEqualTo(OdsFuiouPaymentPushRow.NULLABLE_COLUMNS);
            assertThat(fuiouPayment.schema().storageProfileId()).isEqualTo("doris-example-fuiou-payment-push-v1");
            assertThat(fuiouPayment.schema().table()).isEqualTo("ods_fuiou_payment_push");
            assertThat(fuiouPayment.schema().storageProfileId())
                    .isNotEqualTo(OdsFuiouOrderPushRow.STORAGE_PROFILE_ID);
            ClaimOutputTypeWriter paymentFact = registry.resolve(DwdFuiouPaymentSourceRow.OUTPUT_TYPE);
            assertThat(paymentFact.schema().table()).isEqualTo("dwd_fuiou_payment_source");
            ClaimOutputTypeWriter refundFact = registry.resolve(DwdFuiouRefundSourceRow.OUTPUT_TYPE);
            assertThat(refundFact.schema().table()).isEqualTo("dwd_fuiou_refund_source");
            ClaimOutputTypeWriter jd = registry.resolve(OdsJdNewOrderRow.OUTPUT_TYPE);
            assertThat(jd.nullableColumns()).isEqualTo(OdsJdNewOrderRow.NULLABLE_COLUMNS);
            assertThat(jd.schema().storageProfileId()).isEqualTo("doris-example-jd-new-order-v1");
            assertThat(jd.schema().table()).isEqualTo("ods_jd_new_order");
            assertThat(jd.schema().storageProfileId())
                    .isNotEqualTo(OdsFuiouOrderPushRow.STORAGE_PROFILE_ID)
                    .isNotEqualTo(OdsMeituanOrderRow.STORAGE_PROFILE_ID);

            assertThat(registry.resolve("ODS_PAYMENT_OBSERVATION_POC_V1").nullableColumns()).isEmpty();

            context.close();
        });
    }

    @Test
    void rejectsUnregisteredOutputTypeInsteadOfFallingBack() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            WorkerOutputTypeRegistry registry = context.getBean(WorkerOutputTypeRegistry.class);

            assertThat(registry.supports("UNREGISTERED_OUTPUT_V1")).isFalse();
            assertThatThrownBy(() -> registry.resolve("UNREGISTERED_OUTPUT_V1"))
                    .isInstanceOf(WorkerOutputTypeRegistry.UnsupportedOutputTypeException.class)
                    .hasMessage("UNSUPPORTED_WORKER_OUTPUT_TYPE:UNREGISTERED_OUTPUT_V1");
            context.close();
        });
    }

    @Test
    void duplicateOutputTypeFailsStartup() {
        runner.withBean(
                        "duplicateOdsMeituanOrderWriter",
                        ClaimOutputTypeWriter.class,
                        () -> new DuplicateOutputTypeWriter(
                                OdsMeituanOrderRow.OUTPUT_TYPE, "doris-duplicate-meituan-order-v1"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(
                                    "DUPLICATE_WORKER_OUTPUT_TYPE:" + OdsMeituanOrderRow.OUTPUT_TYPE);
                });
    }

    @Test
    void meituanOrderExecutorOwnsItsOwnTaskType() {
        WorkerExecutorRegistry registry = new WorkerExecutorRegistry(List.of(
                new OrderWorkerExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new PaymentObservationExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new MeituanOrderExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new MeituanRefundExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new MeituanDeliveryExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new MeituanMealExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new TaobaoShangouOrderExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new TaobaoShangouOrderDetailQueryExecutor(
                        new com.fasterxml.jackson.databind.ObjectMapper(),
                        mock(TaobaoOrderQueryClient.class)),
                new TaobaoShangouRefundFoodQueryExecutor(
                        new com.fasterxml.jackson.databind.ObjectMapper(),
                        mock(TaobaoOrderQueryClient.class)),
                new FuiouOrderPushExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new FuiouPaymentPushExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new FuiouPaymentSourceFactExecutor(
                        new com.fasterxml.jackson.databind.ObjectMapper(),
                        mock(PublishedFuiouPaymentLookup.class)),
                new JdNewOrderExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                new JdWaimaiOrderDetailQueryExecutor(
                        new com.fasterxml.jackson.databind.ObjectMapper(),
                        mock(JdOrderQueryClient.class))));

        assertThat(registry.taskTypes()).containsExactlyInAnyOrder(
                "PIPELINE_EXECUTION", "PAYMENT_OBSERVATION",
                MeituanOrderExecutor.TASK_TYPE, MeituanRefundExecutor.TASK_TYPE,
                MeituanDeliveryExecutor.TASK_TYPE, MeituanMealExecutor.TASK_TYPE,
                TaobaoShangouOrderExecutor.TASK_TYPE,
                TaobaoShangouOrderDetailQueryExecutor.TASK_TYPE,
                TaobaoShangouRefundFoodQueryExecutor.TASK_TYPE,
                FuiouOrderPushExecutor.TASK_TYPE,
                FuiouPaymentPushExecutor.TASK_TYPE,
                FuiouPaymentSourceFactExecutor.TASK_TYPE,
                JdNewOrderExecutor.TASK_TYPE,
                JdWaimaiOrderDetailQueryExecutor.TASK_TYPE);
        assertThat(registry.resolve(MeituanOrderExecutor.TASK_TYPE))
                .isInstanceOf(MeituanOrderExecutor.class);
        assertThat(registry.resolve(MeituanRefundExecutor.TASK_TYPE))
                .isInstanceOf(MeituanRefundExecutor.class);
        assertThat(registry.resolve(MeituanDeliveryExecutor.TASK_TYPE))
                .isInstanceOf(MeituanDeliveryExecutor.class);
        assertThat(registry.resolve(MeituanMealExecutor.TASK_TYPE))
                .isInstanceOf(MeituanMealExecutor.class);
        assertThat(registry.resolve(TaobaoShangouOrderExecutor.TASK_TYPE))
                .isInstanceOf(TaobaoShangouOrderExecutor.class);
        assertThat(registry.resolve(TaobaoShangouOrderDetailQueryExecutor.TASK_TYPE))
                .isInstanceOf(TaobaoShangouOrderDetailQueryExecutor.class);
        assertThat(TaobaoShangouOrderDetailQueryExecutor.TASK_TYPE)
                .isNotEqualTo(TaobaoShangouOrderExecutor.TASK_TYPE);
        assertThat(MeituanRefundExecutor.TASK_TYPE).isNotEqualTo(MeituanOrderExecutor.TASK_TYPE);
        assertThat(MeituanDeliveryExecutor.TASK_TYPE).isNotEqualTo(MeituanOrderExecutor.TASK_TYPE);
        assertThat(MeituanMealExecutor.TASK_TYPE).isNotEqualTo(MeituanOrderExecutor.TASK_TYPE);
        assertThat(TaobaoShangouOrderExecutor.TASK_TYPE).isNotEqualTo(MeituanOrderExecutor.TASK_TYPE);
        assertThat(registry.resolve(FuiouOrderPushExecutor.TASK_TYPE))
                .isInstanceOf(FuiouOrderPushExecutor.class);
        assertThat(FuiouOrderPushExecutor.TASK_TYPE).isNotEqualTo(TaobaoShangouOrderExecutor.TASK_TYPE);
        assertThat(registry.resolve(FuiouPaymentPushExecutor.TASK_TYPE))
                .isInstanceOf(FuiouPaymentPushExecutor.class);
        assertThat(FuiouPaymentPushExecutor.TASK_TYPE).isNotEqualTo(FuiouOrderPushExecutor.TASK_TYPE);
        assertThat(registry.resolve(FuiouPaymentSourceFactExecutor.TASK_TYPE))
                .isInstanceOf(FuiouPaymentSourceFactExecutor.class);
        assertThat(FuiouPaymentSourceFactExecutor.TASK_TYPE)
                .isNotEqualTo(FuiouPaymentPushExecutor.TASK_TYPE);
        assertThat(registry.resolve(JdNewOrderExecutor.TASK_TYPE))
                .isInstanceOf(JdNewOrderExecutor.class);
        assertThat(JdNewOrderExecutor.TASK_TYPE).isNotEqualTo(FuiouOrderPushExecutor.TASK_TYPE);
        assertThat(registry.resolve(JdWaimaiOrderDetailQueryExecutor.TASK_TYPE))
                .isInstanceOf(JdWaimaiOrderDetailQueryExecutor.class);
        assertThat(JdWaimaiOrderDetailQueryExecutor.TASK_TYPE).isNotEqualTo(JdNewOrderExecutor.TASK_TYPE);
    }

    @Test
    void rejectsTwoExecutorsDeclaringTheMeituanTaskType() {
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                new WorkerExecutorRegistry(List.of(
                        new MeituanOrderExecutor(new com.fasterxml.jackson.databind.ObjectMapper()),
                        new MeituanOrderExecutor(new com.fasterxml.jackson.databind.ObjectMapper())))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:" + MeituanOrderExecutor.TASK_TYPE);
    }

    /** 只用于制造重复 output_type 的启动失败；读写方法不会被调用。 */
    private record DuplicateOutputTypeWriter(String outputType, String storageProfileId)
            implements ClaimOutputTypeWriter {

        @Override
        public ClaimOutputSchema schema() {
            return new ClaimOutputSchema(
                    outputType,
                    "duplicate_poc",
                    "duplicate-poc",
                    storageProfileId,
                    "duplicate_poc/v1\ntask_id|VARCHAR(128)|NOT_NULL|KEY",
                    List.of(new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false)));
        }

        @Override
        public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public ReadResult read(ClaimIdentity claimIdentity) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public void insert(CanonicalRow row) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public String physicalLocator(ClaimIdentity claimIdentity) {
            throw new UnsupportedOperationException("not used");
        }
    }
}
