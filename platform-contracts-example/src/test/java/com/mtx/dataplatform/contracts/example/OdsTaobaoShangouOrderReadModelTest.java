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
 * 验证淘宝闪购 217 ODS 契约自洽，且与美团数据集完全隔离。
 */
class OdsTaobaoShangouOrderReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndContractIdentity() {
        DatasetReadContract contract = OdsTaobaoShangouOrderReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.taobao-shangou-order");
        assertThat(contract.identity().contractId()).isEqualTo("example.taobao-shangou-order");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsMeituanMealReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("订单号取 message.id");
        assertThat(contract.compatibility().statement()).contains("不推导订单状态");
    }

    @Test
    void shouldExposeOnlyOrderIdEqualsFilter() {
        var capability = OdsTaobaoShangouOrderReadModel.datasetReadContract()
                .queryCapabilities().getFirst();

        assertThat(capability.fields().get(OdsTaobaoShangouOrderReadModel.ORDER_ID_FIELD)
                .filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(capability.fields().get(OdsTaobaoShangouOrderReadModel.CALLBACK_TYPE_FIELD)
                .filterOperators()).isEmpty();
        assertThat(capability.fields().get(OdsTaobaoShangouOrderReadModel.SHOP_ID_FIELD)
                .filterOperators()).isEmpty();
    }

    @Test
    void shouldDeclareNullableShopIdMatchingRowContract() {
        List<String> nullableNames = OdsTaobaoShangouOrderReadModel.datasetReadContract()
                .logicalObjects().getFirst().fields().stream()
                .filter(FieldDefinition::nullable)
                .map(FieldDefinition::name)
                .toList();
        assertThat(nullableNames).containsExactly("shopId");
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsTaobaoShangouOrderReadModel.datasetReadContract();
        QueryDefinition definition = OdsTaobaoShangouOrderReadModel.queryDefinition();

        new QueryDefinitionContractValidator().validate(definition, contract);

        assertThat(definition.queryId()).isEqualTo("taobao-shangou-orders.search");
        assertThat(definition.parameters()).hasSize(1);
        assertThat(definition.filterTemplates()).hasSize(1);
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(1);
        assertThat(new QueryDefinitionDigestCalculator().calculate(definition)).matches("[0-9a-f]{64}");
        assertThat(definition.outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideMeituanDatasets() {
        BusinessDatasetDefinition taobao = new OdsTaobaoShangouOrderDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                taobao,
                new OdsMeituanOrderDatasetDefinition(),
                new OdsMeituanMealDatasetDefinition(),
                new com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition()));

        assertThat(catalog.datasetIds()).contains(
                "dataset.example.taobao-shangou-order",
                "dataset.example.meituan-order",
                "dataset.example.meituan-meal");
        assertThat(catalog.find("dataset.example.taobao-shangou-order")).isSameAs(taobao);
    }

    @Test
    void shouldRejectDuplicateDatasetIdWhenRegisteredTwice() {
        assertThatThrownBy(() -> new DatasetCatalog(List.of(
                new OdsTaobaoShangouOrderDatasetDefinition(),
                new OdsTaobaoShangouOrderDatasetDefinition())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_DATASET_DEFINITION:dataset.example.taobao-shangou-order");
    }
}
