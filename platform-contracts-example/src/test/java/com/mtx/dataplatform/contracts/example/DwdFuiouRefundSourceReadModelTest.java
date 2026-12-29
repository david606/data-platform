package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DwdFuiouRefundSourceReadModelTest {

    @Test
    void shouldRequireOriginalPaymentEvidenceInContract() {
        DatasetReadContract contract = DwdFuiouRefundSourceReadModel.datasetReadContract();
        new QueryDefinitionContractValidator().validate(
                DwdFuiouRefundSourceReadModel.queryDefinition(), contract);
        assertThat(contract.identity().datasetId())
                .isEqualTo("dataset.example.dwd-fuiou-refund-source");
        assertThat(contract.compatibility().statement()).contains("原支付");
        assertThat(DwdFuiouRefundSourceRow.TABLE).isNotEqualTo(DwdFuiouPaymentSourceRow.TABLE);
    }
}
