package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OdsOrderPocReadModelTest {

    private static final String V1_DIGEST = "fdfd7ecae3ed39819ade32b82fb6f512216ceb29b9dd03fa664cfa5b442cf9d3";

    @Test
    void shouldDefineStableOdsOrderContractAndQueryIdentity() {
        var contract = OdsOrderPocReadModel.datasetReadContract();
        var recalculated = OdsOrderPocReadModel.datasetReadContract();
        var query = OdsOrderPocReadModel.queryDefinition();

        assertThat(OdsOrderPocReadModel.DATASET_ID).isEqualTo("dataset.poc.ods-orders");
        assertThat(OdsOrderPocReadModel.DATASET_ID).isNotEqualTo(PocReadModel.DATASET_ID);
        assertThat(contract.identity().datasetId()).isEqualTo(OdsOrderPocReadModel.DATASET_ID);
        assertThat(contract.identity().contractId()).isEqualTo(OdsOrderPocReadModel.CONTRACT_ID);
        assertThat(contract.identity().contractVersion()).isEqualTo(OdsOrderPocReadModel.CONTRACT_VERSION);
        assertThat(contract.identity().schemaVersion()).isEqualTo(OdsOrderPocReadModel.SCHEMA_VERSION);
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract))
                .isEqualTo(recalculated.identity().contractDigest());

        assertThat(contract.logicalObjects()).singleElement()
                .satisfies(object -> {
                    assertThat(object.logicalObjectId()).isEqualTo(OdsOrderPocReadModel.LOGICAL_OBJECT_ID);
                    assertThat(object.physicalMapping().physicalObjectName())
                            .isEqualTo(OdsOrderPocReadModel.PHYSICAL_OBJECT_NAME);
                    assertThat(object.physicalMapping().schemaDigest())
                            .isEqualTo(OdsOrderPocRow.schemaDigest());
                    assertThat(object.physicalMapping().fieldColumns())
                            .containsEntry("field.order-id", "order_id");
                });

        assertThat(query.queryId()).isEqualTo(OdsOrderPocReadModel.QUERY_ID);
        assertThat(query.queryVersion()).isEqualTo(OdsOrderPocReadModel.QUERY_VERSION);
        assertThat(query.executionLimits().timeoutMillis()).isEqualTo(3000);
        assertThat(new QueryDefinitionDigestCalculator().calculate(query))
                .isEqualTo(V1_DIGEST)
                .isEqualTo(new QueryDefinitionDigestCalculator().calculate(OdsOrderPocReadModel.queryDefinition()));
        assertThat(query.contractIdentity()).isEqualTo(contract.identity());
        assertThat(query.logicalObjectId()).isEqualTo(OdsOrderPocReadModel.LOGICAL_OBJECT_ID);
        assertThat(query.outputFieldIds()).containsExactly("field.order-id");
    }

    @Test
    void shouldDefineImmutableV2WithLongerTimeoutAndDistinctDigest() {
        QueryDefinition v1 = OdsOrderPocReadModel.queryDefinition();
        QueryDefinition v2 = OdsOrderPocReadModel.queryDefinitionV2();
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();

        assertThat(v2.queryId()).isEqualTo(OdsOrderPocReadModel.QUERY_ID);
        assertThat(v2.queryVersion()).isEqualTo(OdsOrderPocReadModel.QUERY_VERSION_V2);
        assertThat(v2.executionLimits().timeoutMillis()).isEqualTo(10_000);
        assertThat(v2.contractIdentity()).isEqualTo(v1.contractIdentity());
        assertThat(v2.logicalObjectId()).isEqualTo(v1.logicalObjectId());
        assertThat(v2.outputFieldIds()).isEqualTo(v1.outputFieldIds());
        assertThat(v2.parameters()).isEqualTo(v1.parameters());
        assertThat(v2.filterTemplates()).isEqualTo(v1.filterTemplates());
        assertThat(v2.sortTemplates()).isEqualTo(v1.sortTemplates());
        assertThat(v2.pagePolicy()).isEqualTo(v1.pagePolicy());
        assertThat(v2.executionLimits().maxResultRows()).isEqualTo(v1.executionLimits().maxResultRows());
        assertThat(v2.executionLimits().maxFilterCount()).isEqualTo(v1.executionLimits().maxFilterCount());
        assertThat(v2.executionLimits().maxSortCount()).isEqualTo(v1.executionLimits().maxSortCount());

        String v1Canonical = calculator.canonicalContent(v1);
        String v2Canonical = calculator.canonicalContent(v2);
        assertThat(v1Canonical).contains("\"queryVersion\":\"v1\"").contains("\"timeoutMillis\":3000");
        assertThat(v2Canonical).contains("\"queryVersion\":\"v2\"").contains("\"timeoutMillis\":10000");
        assertThat(v2Canonical.replace("\"queryVersion\":\"v2\"", "\"queryVersion\":\"v1\"")
                .replace("\"timeoutMillis\":10000", "\"timeoutMillis\":3000"))
                .isEqualTo(v1Canonical);
        assertThat(calculator.calculate(v1)).isEqualTo(V1_DIGEST);
        assertThat(calculator.calculate(v2)).isNotEqualTo(calculator.calculate(v1));
        assertThat(calculator.calculate(v2))
                .isEqualTo(calculator.calculate(OdsOrderPocReadModel.queryDefinitionV2()));
    }

    @Test
    void shouldNotChangeWorkerOutputPocReadModel() {
        var workerContract = PocReadModel.datasetReadContract();
        var workerQuery = PocReadModel.queryDefinition();

        assertThat(workerContract.identity().datasetId()).isEqualTo(PocReadModel.DATASET_ID);
        assertThat(workerContract.identity().contractId()).isEqualTo(PocReadModel.CONTRACT_ID);
        assertThat(workerContract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(workerContract));
        assertThat(workerQuery.queryId()).isEqualTo(PocReadModel.QUERY_ID);
        assertThat(workerQuery.queryVersion()).isEqualTo(PocReadModel.QUERY_VERSION);
        assertThat(workerQuery.executionLimits().timeoutMillis()).isEqualTo(3000);
        assertThat(workerQuery.logicalObjectId()).isEqualTo(PocReadModel.LOGICAL_OBJECT_ID);
        assertThat(OdsOrderPocReadModel.CONTRACT_ID).isNotEqualTo(PocReadModel.CONTRACT_ID);
        assertThat(OdsOrderPocReadModel.QUERY_ID).isNotEqualTo(PocReadModel.QUERY_ID);
        assertThat(PocReadModel.queryDefinitionV2().queryVersion()).isEqualTo(PocReadModel.QUERY_VERSION_V2);
        assertThat(PocReadModel.queryDefinitionV2().executionLimits().timeoutMillis()).isEqualTo(10_000);
    }
}