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

class OdsJdNewOrderReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndExactBillIdFilter() {
        DatasetReadContract contract = OdsJdNewOrderReadModel.datasetReadContract();
        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.jd-new-order");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsFuiouOrderPushReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("不映射订单状态");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsJdNewOrderReadModel.BILL_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsJdNewOrderReadModel.datasetReadContract();
        QueryDefinition definition = OdsJdNewOrderReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("jd-new-orders.search");
        assertThat(definition.parameters().getFirst().parameterName()).isEqualTo("billId");
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideExistingDatasets() {
        BusinessDatasetDefinition jd = new OdsJdNewOrderDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                jd,
                new OdsFuiouOrderPushDatasetDefinition(),
                new OdsTaobaoShangouOrderDatasetDefinition()));
        assertThat(catalog.find("dataset.example.jd-new-order")).isSameAs(jd);
    }
}
