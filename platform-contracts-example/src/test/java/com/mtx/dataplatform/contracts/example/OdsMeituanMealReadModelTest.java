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
 * 验证美团出餐 ODS 契约自洽，且与订单、配送数据集完全隔离。
 */
class OdsMeituanMealReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndContractIdentity() {
        DatasetReadContract contract = OdsMeituanMealReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.meituan-meal");
        assertThat(contract.identity().contractId()).isEqualTo("example.meituan-meal");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanDeliveryReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("855 与 969 是两次独立观察");
        assertThat(contract.compatibility().statement()).contains("不伪造支付、出餐完成时间");
    }

    @Test
    void shouldExposeOnlyOrderIdEqualsFilter() {
        var capability = OdsMeituanMealReadModel.datasetReadContract().queryCapabilities().getFirst();

        assertThat(capability.fields().get(OdsMeituanMealReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsMeituanMealReadModel.FOOD_DONE_STATUS_FIELD)
                .filterOperators()).isEmpty();
        assertThat(capability.fields().get(OdsMeituanMealReadModel.CALLBACK_TYPE_FIELD)
                .filterOperators()).isEmpty();
    }

    @Test
    void shouldDeclareNullableTypeSpecificFieldsMatchingRowContract() {
        List<String> nullableNames = OdsMeituanMealReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields().stream()
                .filter(FieldDefinition::nullable)
                .map(FieldDefinition::name)
                .toList();
        assertThat(nullableNames).containsExactly(
                "foodDoneStatus", "onTimeStatus", "notOnTimeReasonType", "mealUpdatedAt",
                "rawSource", "wmOrderIdView");
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsMeituanMealReadModel.datasetReadContract();
        QueryDefinition definition = OdsMeituanMealReadModel.queryDefinition();

        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.queryId()).isEqualTo("meituan-meals.search");
        assertThat(definition.parameters()).hasSize(1);
        assertThat(definition.filterTemplates()).hasSize(1);
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(1);
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition)).matches("[0-9a-f]{64}");
        assertThat(definition.outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideOrderAndDeliveryDatasets() {
        BusinessDatasetDefinition meal = new OdsMeituanMealDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                meal,
                new OdsMeituanOrderDatasetDefinition(),
                new OdsMeituanDeliveryDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition()));

        assertThat(catalog.datasetIds()).contains(
                "dataset.example.meituan-meal",
                "dataset.example.meituan-order",
                "dataset.example.meituan-delivery");
        assertThat(catalog.find("dataset.example.meituan-meal")).isSameAs(meal);
    }

    @Test
    void shouldRejectDuplicateDatasetIdWhenRegisteredTwice() {
        assertThatThrownBy(() -> new DatasetCatalog(List.of(
                new OdsMeituanMealDatasetDefinition(),
                new OdsMeituanMealDatasetDefinition())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_DATASET_DEFINITION:dataset.example.meituan-meal");
    }
}
