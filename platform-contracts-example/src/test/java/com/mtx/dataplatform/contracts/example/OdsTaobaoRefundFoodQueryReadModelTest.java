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

class OdsTaobaoRefundFoodQueryReadModelTest {

    @Test
    void shouldDeclareIndependentDatasetAndOrderIdFilter() {
        DatasetReadContract contract = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract();
        assertThat(contract.identity().datasetId()).isEqualTo("dataset.example.taobao-refund-food-query");
        assertThat(contract.identity().datasetId())
                .isNotEqualTo(OdsTaobaoOrderDetailQueryReadModel.datasetReadContract().identity().datasetId())
                .isNotEqualTo(OdsTaobaoShangouOrderReadModel.datasetReadContract().identity().datasetId());
        assertThat(contract.queryCapabilities().getFirst().fields()
                .get(OdsTaobaoRefundFoodQueryReadModel.ORDER_ID_FIELD).filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        QueryDefinition definition = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        new QueryDefinitionContractValidator().validate(definition, contract);
        assertThat(definition.queryId()).isEqualTo("taobao-refund-food-queries.search");
        BusinessDatasetDefinition dataset = new OdsTaobaoRefundFoodQueryDatasetDefinition();
        assertThat(dataset.datasetId()).isEqualTo(OdsTaobaoRefundFoodQueryReadModel.DATASET_ID);
    }

    @Test
    void catalogExposesOnlyQueryV2BoundToContractV2() {
        DatasetReadContract contract = OdsTaobaoRefundFoodQueryReadModel.datasetReadContract();
        QueryDefinition query = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(new OdsTaobaoRefundFoodQueryDatasetDefinition()));

        assertThat(contract.identity().contractVersion()).isEqualTo("v2");
        assertThat(contract.identity().schemaVersion()).isEqualTo("ods-taobao-refund-food-query-v1");
        assertThat(contract.compatibility().statement()).contains("23/25/33/35/37/39");
        assertThat(contract.compatibility().statement()).doesNotContain("为 33/35/39；");
        assertThat(contract.identity().contractDigest())
                .isNotEqualTo("f224600b71cebccf0b0f6a6a6e0345e8435a12ba18e3b1fdae9657c7f7aba17d");
        assertThat(query.queryVersion()).isEqualTo("v2");
        assertThat(query.contractIdentity()).isEqualTo(contract.identity());
        assertThat(query.contractIdentity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        new QueryDefinitionContractValidator().validate(query, contract);

        assertThat(catalog.readContracts()).hasSize(1);
        assertThat(catalog.readContracts().getFirst().identity().contractVersion()).isEqualTo("v2");
        assertThat(catalog.queryDefinitions()).hasSize(1);
        assertThat(catalog.queryDefinitions().getFirst().queryVersion()).isEqualTo("v2");
        assertThat(catalog.queryDefinitions())
                .noneMatch(definition -> "v1".equals(definition.queryVersion()));
    }
}
