package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OdsOrderPocReadModelTest {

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
        assertThat(new QueryDefinitionDigestCalculator().calculate(query))
                .isEqualTo(new QueryDefinitionDigestCalculator().calculate(OdsOrderPocReadModel.queryDefinition()));
        assertThat(query.contractIdentity()).isEqualTo(contract.identity());
        assertThat(query.logicalObjectId()).isEqualTo(OdsOrderPocReadModel.LOGICAL_OBJECT_ID);
        assertThat(query.outputFieldIds()).containsExactly("field.order-id");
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
        assertThat(workerQuery.logicalObjectId()).isEqualTo(PocReadModel.LOGICAL_OBJECT_ID);
        assertThat(OdsOrderPocReadModel.CONTRACT_ID).isNotEqualTo(PocReadModel.CONTRACT_ID);
        assertThat(OdsOrderPocReadModel.QUERY_ID).isNotEqualTo(PocReadModel.QUERY_ID);
    }
}