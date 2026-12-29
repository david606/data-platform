package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OdsFuiouPaymentPushReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndExactPaySsnFilter() {
        DatasetReadContract contract = OdsFuiouPaymentPushReadModel.datasetReadContract();
        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.fuiou-payment-push");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsFuiouOrderPushReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("不生成支付事实");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsFuiouPaymentPushReadModel.PAY_SSN_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsFuiouPaymentPushReadModel.datasetReadContract();
        QueryDefinition definition = OdsFuiouPaymentPushReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("fuiou-payment-pushes.search");
        assertThat(definition.parameters().getFirst().parameterName()).isEqualTo("paySsn");
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideOrderPush() {
        BusinessDatasetDefinition payment = new OdsFuiouPaymentPushDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                payment,
                new OdsFuiouOrderPushDatasetDefinition()));
        assertThat(catalog.find("dataset.example.fuiou-payment-push")).isSameAs(payment);
        assertThat(catalog.find("dataset.example.fuiou-order-push")).isNotNull();
    }
}
