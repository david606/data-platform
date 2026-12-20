package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证支付观察数据集契约与查询定义的自洽性，以及与 ODS Order 的隔离性。
 *
 * <p>本测试不访问数据库、不启动 Spring：它只证明「契约 + 查询」在语义上可被平台接受，
 * 且不会与既有 ODS Order 数据集发生身份或摘要冲突。</p>
 */
class OdsPaymentPocReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndContractIdentity() {
        DatasetReadContract contract = OdsPaymentPocReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.poc.ods-payments");
        assertThat(contract.identity().contractId()).isEqualTo("poc.ods-payment");
        assertThat(contract.status()).isEqualTo(DatasetReadContract.Status.DRAFT);
        assertThat(contract.identity().contractDigest()).matches("[0-9a-f]{64}");
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
    }

    @Test
    void shouldNotCollideWithAnyOdsOrderContract() {
        var payment = OdsPaymentPocReadModel.datasetReadContract().identity();
        var order = OdsOrderPocReadModel.datasetReadContract().identity();
        var orderV2 = OdsOrderV2PocReadModel.datasetReadContract().identity();

        assertThat(payment.datasetId())
                .isNotEqualTo(order.datasetId())
                .isNotEqualTo(orderV2.datasetId());
        assertThat(payment.contractDigest())
                .isNotEqualTo(order.contractDigest())
                .isNotEqualTo(orderV2.contractDigest());
        // 物理表与 Storage Profile 也必须独立，否则两条链路会写到同一张表。
        assertThat(OdsPaymentPocReadModel.PHYSICAL_OBJECT_NAME)
                .isNotEqualTo(OdsOrderPocReadModel.PHYSICAL_OBJECT_NAME);
        assertThat(OdsPaymentPocReadModel.STORAGE_PROFILE_ID)
                .isNotEqualTo(OdsOrderPocReadModel.STORAGE_PROFILE_ID);
    }

    @Test
    void shouldExposeOrderIdFilterAndFourProjectableFields() {
        DatasetReadContract contract = OdsPaymentPocReadModel.datasetReadContract();
        var capability = contract.queryCapabilities().getFirst();

        assertThat(capability.fields().get(OdsPaymentPocReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(com.mtx.dataplatform.contracts.QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsPaymentPocReadModel.AMOUNT_FIELD).filterOperators())
                .isEmpty();
        assertThat(capability.fields()).containsOnlyKeys(
                OdsPaymentPocReadModel.ORDER_ID_FIELD,
                OdsPaymentPocReadModel.PAY_TYPE_FIELD,
                OdsPaymentPocReadModel.AMOUNT_FIELD,
                OdsPaymentPocReadModel.CURRENCY_FIELD);
    }

    @Test
    void shouldDeclareDecimalAmountMatchingPhysicalColumn() {
        DatasetReadContract contract = OdsPaymentPocReadModel.datasetReadContract();
        var amount = contract.logicalObjects().getFirst().fields().stream()
                .filter(field -> field.fieldId().equals(OdsPaymentPocReadModel.AMOUNT_FIELD))
                .findFirst()
                .orElseThrow();

        assertThat(amount.logicalType()).isEqualTo(com.mtx.dataplatform.contracts.FieldDefinition.LogicalType.DECIMAL);
        assertThat(amount.precision()).isEqualTo(18);
        assertThat(amount.scale()).isEqualTo(2);
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsPaymentPocReadModel.datasetReadContract();
        QueryDefinition definition = OdsPaymentPocReadModel.queryDefinition();

        // 复用平台既有校验：投影/过滤/排序能力必须被绑定契约允许。
        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.contractIdentity()).isEqualTo(contract.identity());
        assertThat(definition.queryId()).isEqualTo("ods-payments.search");
        assertThat(definition.queryVersion()).isEqualTo("v1");
        assertThat(definition.parameters()).hasSize(1);
        assertThat(definition.parameters().getFirst().required()).isFalse();
        assertThat(definition.filterTemplates()).hasSize(1);
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(1);
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition)).matches("[0-9a-f]{64}");
    }

    @Test
    void shouldBindQueryToPaymentContractNotOrderContract() {
        QueryDefinition definition = OdsPaymentPocReadModel.queryDefinition();

        assertThat(definition.contractIdentity().contractId()).isEqualTo("poc.ods-payment");
        assertThat(definition.contractIdentity().contractId())
                .isNotEqualTo(OdsOrderPocReadModel.CONTRACT_ID);
        assertThat(definition.contractIdentity().schemaVersion())
                .isEqualTo(OdsPaymentPocReadModel.SCHEMA_VERSION);
    }
}
