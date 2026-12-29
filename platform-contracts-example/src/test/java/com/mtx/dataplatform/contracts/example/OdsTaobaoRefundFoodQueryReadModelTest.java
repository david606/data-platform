package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OdsTaobaoRefundFoodQueryReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract();
        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.taobao-refund-food-query");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsTaobaoOrderDetailQueryReadModel.datasetReadContract().identity().datasetId())
                .isNotEqualTo(OdsTaobaoShangouOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsTaobaoRefundFoodQueryReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        QueryDefinition definition = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("taobao-refund-food-queries.search");
        BusinessDatasetDefinition dataset = new OdsTaobaoRefundFoodQueryDatasetDefinition();
        assertThat(dataset.datasetId()).isEqualTo(OdsTaobaoRefundFoodQueryReadModel.DATASET_ID);
    }
}
