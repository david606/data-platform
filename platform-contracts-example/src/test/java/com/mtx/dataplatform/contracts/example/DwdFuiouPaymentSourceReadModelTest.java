package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DwdFuiouPaymentSourceReadModelTest {

    @Test
    void shouldDeclareWeakOrderQuerySeparatelyFromPaySsn() {
        DatasetReadContract contract = DwdFuiouPaymentSourceReadModel.datasetReadContract();
        QueryDefinition paySsn = DwdFuiouPaymentSourceReadModel.queryDefinition();
        QueryDefinition weakOrder = DwdFuiouPaymentSourceReadModel.weakOrderQueryDefinition();
        new QueryDefinitionContractValidator().validate(paySsn, contract);
        new QueryDefinitionContractValidator().validate(weakOrder, contract);
        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.dwd-fuiou-payment-source");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsFuiouPaymentPushReadModel.DATASET_ID);
        assertThat(contract.compatibility().statement()).contains("弱关联").contains("不是清算到账");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(DwdFuiouPaymentSourceReadModel.ORDER_NO_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(weakOrder.queryId()).isEqualTo("dwd-fuiou-payment-sources.weak-order.search");
        assertThat(paySsn.queryId()).isNotEqualTo(weakOrder.queryId());
    }
}
