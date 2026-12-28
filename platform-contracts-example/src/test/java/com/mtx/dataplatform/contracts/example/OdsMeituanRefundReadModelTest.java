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
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证美团退款 ODS 契约自洽，且与订单数据集完全隔离。
 */
class OdsMeituanRefundReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndContractIdentity() {
        DatasetReadContract contract = OdsMeituanRefundReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.meituan-refund");
        assertThat(contract.identity().contractId()).isEqualTo("example.meituan-refund");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("agree 不是到账成功");
        assertThat(contract.compatibility().statement()).contains("不提供支付交易号");
    }

    @Test
    void shouldExposeOnlyRefundIdAndOrderIdEqualsFilters() {
        var capability = OdsMeituanRefundReadModel.datasetReadContract().queryCapabilities().getFirst();

        assertThat(capability.fields().get(OdsMeituanRefundReadModel.REFUND_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsMeituanRefundReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsMeituanRefundReadModel.RAW_NOTIFY_TYPE_FIELD).filterOperators())
                .isEmpty();
        assertThat(capability.fields().get(OdsMeituanRefundReadModel.REFUND_AMOUNT_FIELD).filterOperators())
                .isEmpty();
    }

    @Test
    void shouldDeclareNullableAmountMatchingRowContract() {
        List<String> nullableNames = OdsMeituanRefundReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields().stream()
                .filter(FieldDefinition::nullable)
                .map(FieldDefinition::name)
                .toList();
        assertThat(nullableNames).containsExactly("refundAmountYuan");
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsMeituanRefundReadModel.datasetReadContract();
        QueryDefinition definition = OdsMeituanRefundReadModel.queryDefinition();

        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.queryId()).isEqualTo("meituan-refunds.search");
        assertThat(definition.parameters()).hasSize(2);
        assertThat(definition.filterTemplates()).hasSize(2);
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(2);
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition)).matches("[0-9a-f]{64}");
        assertThat(definition.outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideOrderDataset() {
        BusinessDatasetDefinition refund = new OdsMeituanRefundDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                refund,
                new OdsMeituanOrderDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition()));

        assertThat(catalog.datasetIds()).contains(
                "dataset.example.meituan-refund", "dataset.example.meituan-order");
        assertThat(catalog.find("dataset.example.meituan-refund")).isSameAs(refund);
    }

    @Test
    void shouldRejectDuplicateDatasetIdWhenRegisteredTwice() {
        assertThatThrownBy(() -> new DatasetCatalog(List.of(
                new OdsMeituanRefundDatasetDefinition(),
                new OdsMeituanRefundDatasetDefinition())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_DATASET_DEFINITION:dataset.example.meituan-refund");
    }
}
