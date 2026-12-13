package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PocReadModelTest {

    @Test
    void shouldBindTheQueryToTheExactWorkerOutputContract() {
        var contract = PocReadModel.datasetReadContract();
        var query = PocReadModel.queryDefinition();

        assertThat(contract.identity().datasetId()).isEqualTo(PocReadModel.DATASET_ID);
        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        assertThat(contract.logicalObjects()).singleElement()
                .extracting(object -> object.logicalObjectId())
                .isEqualTo(PocReadModel.LOGICAL_OBJECT_ID);
        assertThat(contract.logicalObjects().getFirst().physicalMapping().fieldColumns())
                .containsEntry("field.order-id", "order_id");
        assertThat(query.contractIdentity()).isEqualTo(contract.identity());
        assertThat(query.logicalObjectId()).isEqualTo(PocReadModel.LOGICAL_OBJECT_ID);
    }
}
