package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DwdTaobaoShangouOrderHeaderReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = DwdTaobaoShangouOrderHeaderReadModel.datasetReadContract();
        QueryDefinition query = DwdTaobaoShangouOrderHeaderReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(query, contract);
        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.dwd-taobao-shangou-order-header");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsTaobaoShangouOrderReadModel.DATASET_ID);
        assertThat(contract.compatibility().statement()).contains("GETORDER_STATUS_PASSTHROUGH");
        assertThat(contract.compatibility().statement()).contains("totalPrice");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(DwdTaobaoShangouOrderHeaderReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(query.queryId()).isEqualTo("dwd-taobao-shangou-order-headers.search");
        assertThat(DwdTaobaoShangouOrderHeaderRow.NULLABLE_COLUMNS).containsExactly("shop_id");
    }
}
