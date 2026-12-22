package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocReadModel;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证美团订单 ODS 的契约自洽性与隔离性。
 *
 * <p>不访问数据库、不启动 Spring：只证明「契约 + 查询」在语义上可被平台接受，
 * 且与两条既有 POC 数据集在 datasetId / 契约摘要 / 物理表 / Storage Profile 上完全独立。</p>
 */
class OdsMeituanOrderReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndContractIdentity() {
        DatasetReadContract contract = OdsMeituanOrderReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.meituan-order");
        assertThat(contract.identity().contractId()).isEqualTo("example.meituan-order");
        assertThat(contract.status()).isEqualTo(DatasetReadContract.Status.DRAFT);
        assertThat(contract.identity().contractDigest()).matches("[0-9a-f]{64}");
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
    }

    @Test
    void shouldNotCollideWithAnyPocDataset() {
        var meituan = OdsMeituanOrderReadModel.datasetReadContract().identity();
        var order = OdsOrderPocReadModel.datasetReadContract().identity();
        var payment = OdsPaymentPocReadModel.datasetReadContract().identity();

        assertThat(meituan.datasetId())
                .isNotEqualTo(order.datasetId())
                .isNotEqualTo(payment.datasetId());
        assertThat(meituan.contractDigest())
                .isNotEqualTo(order.contractDigest())
                .isNotEqualTo(payment.contractDigest());
        // 物理表与 Storage Profile 必须独立，否则会写到同一张表或路由歧义。
        assertThat(OdsMeituanOrderRow.TABLE).isEqualTo("ods_meituan_order");
        assertThat(OdsMeituanOrderRow.TABLE)
                .isNotEqualTo(OdsOrderPocRow.TABLE)
                .isNotEqualTo(OdsPaymentPocRow.TABLE);
        assertThat(OdsMeituanOrderRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsOrderPocRow.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsPaymentPocRow.STORAGE_PROFILE_ID);
        assertThat(OdsMeituanOrderRow.OUTPUT_TYPE)
                .isNotEqualTo(OdsOrderPocRow.OUTPUT_TYPE)
                .isNotEqualTo(OdsPaymentPocRow.OUTPUT_TYPE);
        assertThat(OdsMeituanOrderRow.schemaDigest())
                .isNotEqualTo(OdsOrderPocRow.schemaDigest())
                .isNotEqualTo(OdsPaymentPocRow.schemaDigest());
    }

    @Test
    void shouldExposeOnlyOrderIdFilterAndMinimalCapabilities() {
        DatasetReadContract contract = OdsMeituanOrderReadModel.datasetReadContract();
        var capability = contract.queryCapabilities().getFirst();

        // 只有 order_id 开放精确过滤；其余字段仅可投影。
        assertThat(capability.fields().get(OdsMeituanOrderReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsMeituanOrderReadModel.TOTAL_AMOUNT_FIELD).filterOperators())
                .isEmpty();
        assertThat(capability.fields().get(OdsMeituanOrderReadModel.TOTAL_AMOUNT_FIELD).sortable())
                .isFalse();
        assertThat(capability.fields()).containsOnlyKeys(
                OdsMeituanOrderReadModel.ORDER_ID_FIELD,
                OdsMeituanOrderReadModel.CALLBACK_TYPE_FIELD,
                OdsMeituanOrderReadModel.SOURCE_APP_ID_FIELD,
                OdsMeituanOrderReadModel.POI_CODE_FIELD,
                OdsMeituanOrderReadModel.POI_NAME_FIELD,
                OdsMeituanOrderReadModel.RAW_STATUS_FIELD,
                OdsMeituanOrderReadModel.RAW_PAY_TYPE_FIELD,
                OdsMeituanOrderReadModel.TOTAL_AMOUNT_FIELD,
                OdsMeituanOrderReadModel.ORIGINAL_AMOUNT_FIELD,
                OdsMeituanOrderReadModel.SHIPPING_FEE_FIELD,
                OdsMeituanOrderReadModel.ONLINE_PAYMENT_CENT_FIELD,
                OdsMeituanOrderReadModel.POI_RECEIVE_CENT_FIELD,
                OdsMeituanOrderReadModel.LOGISTICS_FEE_CENT_FIELD,
                OdsMeituanOrderReadModel.PLATFORM_SERVICE_FEE_CENT_FIELD,
                OdsMeituanOrderReadModel.ITEM_COUNT_FIELD,
                OdsMeituanOrderReadModel.ORDER_CREATED_AT_FIELD,
                OdsMeituanOrderReadModel.SOURCE_EVENT_AT_FIELD,
                OdsMeituanOrderReadModel.SOURCE_UPDATED_AT_FIELD);
    }

    @Test
    void shouldDeclareDecimalAmountsAndLongCents() {
        var fields = OdsMeituanOrderReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields();

        assertThat(field(fields, OdsMeituanOrderReadModel.TOTAL_AMOUNT_FIELD))
                .satisfies(definition -> {
                    assertThat(definition.logicalType()).isEqualTo(FieldDefinition.LogicalType.DECIMAL);
                    assertThat(definition.precision()).isEqualTo(18);
                    assertThat(definition.scale()).isEqualTo(2);
                });
        // 分值是整数，不能声明为 DECIMAL，否则调用方会误以为可以带小数。
        assertThat(field(fields, OdsMeituanOrderReadModel.ONLINE_PAYMENT_CENT_FIELD).logicalType())
                .isEqualTo(FieldDefinition.LogicalType.LONG);
        assertThat(field(fields, OdsMeituanOrderReadModel.ITEM_COUNT_FIELD).logicalType())
                .isEqualTo(FieldDefinition.LogicalType.INTEGER);
    }

    @Test
    void shouldDeclareNullableFieldsMatchingRowNullableColumns() {
        var fields = OdsMeituanOrderReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields();

        // 契约 nullable 声明必须与 OdsMeituanOrderRow.NULLABLE_COLUMNS 一一对应。
        List<String> nullableNames = fields.stream()
                .filter(FieldDefinition::nullable)
                .map(FieldDefinition::name)
                .sorted()
                .toList();
        assertThat(nullableNames).containsExactly(
                "logisticsFeeCent", "onlinePaymentCent", "platformServiceFeeCent",
                "poiName", "poiReceiveCent", "sourceUpdatedAt");
        assertThat(OdsMeituanOrderRow.NULLABLE_COLUMNS).hasSize(nullableNames.size());
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsMeituanOrderReadModel.datasetReadContract();
        QueryDefinition definition = OdsMeituanOrderReadModel.queryDefinition();

        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.contractIdentity()).isEqualTo(contract.identity());
        assertThat(definition.queryId()).isEqualTo("meituan-orders.search");
        assertThat(definition.queryVersion()).isEqualTo("v1");
        assertThat(definition.parameters()).hasSize(1);
        assertThat(definition.parameters().getFirst().required()).isFalse();
        assertThat(definition.filterTemplates()).hasSize(1);
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(1);
        assertThat(definition.executionLimits().maxSortCount()).isZero();
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition)).matches("[0-9a-f]{64}");
    }

    @Test
    void shouldProjectEveryFieldTheContractExposes() {
        DatasetReadContract contract = OdsMeituanOrderReadModel.datasetReadContract();
        QueryDefinition definition = OdsMeituanOrderReadModel.queryDefinition();

        // 投影集合必须与逻辑对象字段一致，否则「契约里有但查不到」会造成误判。
        assertThat(definition.outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideExistingDatasets() {
        BusinessDatasetDefinition meituan = new OdsMeituanOrderDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                meituan,
                new com.mtx.dataplatform.contracts.poc.WorkerOutputPocDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsOrderV2PocDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsPaymentPocDatasetDefinition()));

        assertThat(catalog.datasetIds()).contains("dataset.example.meituan-order");
        assertThat(catalog.datasetIds()).hasSize(5);
        assertThat(catalog.find("dataset.example.meituan-order")).isSameAs(meituan);
    }

    @Test
    void shouldRejectDuplicateDatasetIdWhenRegisteredTwice() {
        assertThatThrownBy(() -> new DatasetCatalog(List.of(
                new OdsMeituanOrderDatasetDefinition(),
                new OdsMeituanOrderDatasetDefinition())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_DATASET_DEFINITION:dataset.example.meituan-order");
    }

    @Test
    void shouldKeepNullableColumnsOutOfClaimIdentityAndInputEvidence() {
        // 可空声明不得扩大到 Claim 四元组或输入证据列（B1 明确禁止）。
        assertThat(OdsMeituanOrderRow.NULLABLE_COLUMNS)
                .doesNotContain("task_id", "attempt_id", "fencing_token", "claim_generation",
                        "input_ref", "input_version", "input_content_type", "raw_payload_sha256",
                        "order_id", "raw_status", "raw_pay_type", "total_amount_yuan");
    }

    private static FieldDefinition field(List<FieldDefinition> fields, String fieldId) {
        return fields.stream()
                .filter(candidate -> candidate.fieldId().equals(fieldId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("missing field: " + fieldId));
    }
}
