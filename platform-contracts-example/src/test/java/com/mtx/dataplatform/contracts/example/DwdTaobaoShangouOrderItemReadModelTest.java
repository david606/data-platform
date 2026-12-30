package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DwdTaobaoShangouOrderItemReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = DwdTaobaoShangouOrderItemReadModel.datasetReadContract();
        QueryDefinition query = DwdTaobaoShangouOrderItemReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(query, contract);
        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.dwd-taobao-shangou-order-item");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(DwdTaobaoShangouOrderHeaderReadModel.DATASET_ID);
        assertThat(contract.compatibility().statement()).contains("PACKAGE_CHILD");
        assertThat(contract.compatibility().statement()).contains("UNVERIFIED");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(DwdTaobaoShangouOrderItemReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(query.queryId()).isEqualTo("dwd-taobao-shangou-order-items.search");
        assertThat(DwdTaobaoShangouOrderItemRow.NULLABLE_COLUMNS)
                .contains("line_amount", "user_pay_amount", "parent_item_line_key");
    }
}
