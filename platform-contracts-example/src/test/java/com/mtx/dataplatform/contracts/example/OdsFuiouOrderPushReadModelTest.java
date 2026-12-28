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

class OdsFuiouOrderPushReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndExactOrderNoFilter() {
        DatasetReadContract contract = OdsFuiouOrderPushReadModel.datasetReadContract();

        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.fuiou-order-push");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsTaobaoShangouOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.compatibility().statement()).contains("不映射堂食");
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsFuiouOrderPushReadModel.ORDER_NO_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
    }

    @Test
    void shouldProduceQueryDefinitionAcceptedByContractValidator() {
        DatasetReadContract contract = OdsFuiouOrderPushReadModel.datasetReadContract();
        QueryDefinition definition = OdsFuiouOrderPushReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("fuiou-order-pushes.search");
        assertThat(definition.parameters().getFirst().parameterName()).isEqualTo("orderNo");
    }

    @Test
    void shouldBeAcceptedByDatasetCatalogAlongsideExistingDatasets() {
        BusinessDatasetDefinition fuiou = new OdsFuiouOrderPushDatasetDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                fuiou,
                new OdsTaobaoShangouOrderDatasetDefinition(),
                new OdsMeituanOrderDatasetDefinition()));
        assertThat(catalog.find("dataset.example.fuiou-order-push")).isSameAs(fuiou);
    }
}
