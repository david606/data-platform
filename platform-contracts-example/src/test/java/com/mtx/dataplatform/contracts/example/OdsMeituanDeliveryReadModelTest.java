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
 * 验证美团配送 ODS 契约自洽，且与订单、退款数据集完全隔离。
 */
class OdsMeituanDeliveryReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndContractIdentity() {
        DatasetReadContract contract = OdsMeituanDeliveryReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.meituan-delivery");
        assertThat(contract.identity().contractId()).isEqualTo("example.meituan-delivery");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanRefundReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("不映射标准履约状态");
        assertThat(contract.compatibility().statement()).contains("不保存配送员姓名");
    }

    @Test
    void shouldExposeOnlyOrderIdEqualsFilter() {
        var capability = OdsMeituanDeliveryReadModel.datasetReadContract().queryCapabilities().getFirst();

        assertThat(capability.fields().get(OdsMeituanDeliveryReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsMeituanDeliveryReadModel.RAW_LOGISTICS_STATUS_FIELD)
                .filterOperators()).isEmpty();
        assertThat(capability.fields().get(OdsMeituanDeliveryReadModel.LOGISTICS_CODE_FIELD)
                .filterOperators()).isEmpty();
    }

    @Test
    void shouldDeclareNullableLogisticsCodeMatchingRowContract() {
        List<String> nullableNames = OdsMeituanDeliveryReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields().stream()
                .filter(FieldDefinition::nullable)
                .map(FieldDefinition::name)
                .toList();
        assertThat(nullableNames).containsExactly("logisticsCode");
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsMeituanDeliveryReadModel.datasetReadContract();
        QueryDefinition definition = OdsMeituanDeliveryReadModel.queryDefinition();

        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.queryId()).isEqualTo("meituan-deliveries.search");
        assertThat(definition.parameters()).hasSize(1);
        assertThat(definition.filterTemplates()).hasSize(1);
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(1);
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition)).matches("[0-9a-f]{64}");
        assertThat(definition.outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideOrderAndRefundDatasets() {
        BusinessDatasetDefinition delivery = new OdsMeituanDeliveryDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                delivery,
                new OdsMeituanOrderDatasetDefinition(),
                new OdsMeituanRefundDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition()));

        assertThat(catalog.datasetIds()).contains(
                "dataset.example.meituan-delivery",
                "dataset.example.meituan-order",
                "dataset.example.meituan-refund");
        assertThat(catalog.find("dataset.example.meituan-delivery")).isSameAs(delivery);
    }

    @Test
    void shouldRejectDuplicateDatasetIdWhenRegisteredTwice() {
        assertThatThrownBy(() -> new DatasetCatalog(List.of(
                new OdsMeituanDeliveryDatasetDefinition(),
                new OdsMeituanDeliveryDatasetDefinition())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_DATASET_DEFINITION:dataset.example.meituan-delivery");
    }
}
