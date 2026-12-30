package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DwdJdWaimaiOrderHeaderReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = DwdJdWaimaiOrderHeaderReadModel.datasetReadContract();
        QueryDefinition query = DwdJdWaimaiOrderHeaderReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(query, contract);
        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.dwd-jd-waimai-order-header");
        assertThat(contract.compatibility().statement()).contains("ORDER_ES_QUERY_STATUS_PASSTHROUGH");
        assertThat(contract.compatibility().statement()).contains("orderTotalMoney");
        assertThat(contract.compatibility().statement()).contains("statusId");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(DwdJdWaimaiOrderHeaderReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(query.queryId()).isEqualTo("dwd-jd-waimai-order-headers.search");
        assertThat(DwdJdWaimaiOrderHeaderRow.NULLABLE_COLUMNS).isEmpty();
    }
}
