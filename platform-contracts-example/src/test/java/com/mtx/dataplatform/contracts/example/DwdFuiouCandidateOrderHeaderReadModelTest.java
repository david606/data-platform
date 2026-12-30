package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DwdFuiouCandidateOrderHeaderReadModelTest {

    @Test
    void shouldDeclareCandidateDatasetAndOrderNoFilter() {
        DatasetReadContract contract = DwdFuiouCandidateOrderHeaderReadModel.datasetReadContract();
        QueryDefinition query = DwdFuiouCandidateOrderHeaderReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(query, contract);
        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.dwd-fuiou-candidate-order-header");
        assertThat(contract.compatibility().statement()).contains("UNCONFIRMED");
        assertThat(contract.compatibility().statement()).contains("不得描述为已确认堂食订单");
        assertThat(contract.compatibility().statement()).contains("FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(DwdFuiouCandidateOrderHeaderReadModel.ORDER_NO_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(query.queryId()).isEqualTo("dwd-fuiou-candidate-order-headers.search");
        assertThat(DwdFuiouCandidateOrderHeaderRow.NULLABLE_COLUMNS).isEmpty();
        assertThat(DwdFuiouCandidateOrderHeaderRow.AMOUNT_UNIT).isEqualTo("UNCONFIRMED");
        assertThat(DwdFuiouCandidateOrderHeaderRow.TIME_EPOCH).isEqualTo("UNCONFIRMED");
    }
}
