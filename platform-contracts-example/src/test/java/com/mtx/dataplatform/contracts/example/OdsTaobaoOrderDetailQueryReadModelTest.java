package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OdsTaobaoOrderDetailQueryReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = OdsTaobaoOrderDetailQueryReadModel.datasetReadContract();
        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.taobao-order-detail-query");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsTaobaoShangouOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsTaobaoOrderDetailQueryReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        QueryDefinition definition = OdsTaobaoOrderDetailQueryReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("taobao-order-detail-queries.search");
    }
}
