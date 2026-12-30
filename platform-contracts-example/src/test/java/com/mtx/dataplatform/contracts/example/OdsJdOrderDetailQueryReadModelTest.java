package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OdsJdOrderDetailQueryReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = OdsJdOrderDetailQueryReadModel.datasetReadContract();
        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.jd-order-detail-query");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsJdNewOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsJdOrderDetailQueryReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        QueryDefinition definition = OdsJdOrderDetailQueryReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("jd-order-detail-queries.search");
    }
}
