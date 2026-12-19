package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PocReadModelTest {

    private static final String V1_DIGEST = "dffe6fef449d687d34d62c9e63b74a223050fc3bf7339080290c5e0b2da01f63";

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
        assertThat(query.queryVersion()).isEqualTo(PocReadModel.QUERY_VERSION);
        assertThat(query.executionLimits().timeoutMillis()).isEqualTo(3000);
        assertThat(new QueryDefinitionDigestCalculator().calculate(query)).isEqualTo(V1_DIGEST);
    }

    @Test
    void shouldDefineImmutableV2WithLongerTimeoutAndDistinctDigest() {
        QueryDefinition v1 = PocReadModel.queryDefinition();
        QueryDefinition v2 = PocReadModel.queryDefinitionV2();
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();

        assertThat(v2.queryId()).isEqualTo(PocReadModel.QUERY_ID);
        assertThat(v2.queryVersion()).isEqualTo(PocReadModel.QUERY_VERSION_V2);
        assertThat(v2.executionLimits().timeoutMillis()).isEqualTo(10_000);
        assertSameQuerySemanticsExceptVersionAndTimeout(v1, v2);

        String v1Canonical = calculator.canonicalContent(v1);
        String v2Canonical = calculator.canonicalContent(v2);
        assertThat(v1Canonical).contains("\"queryVersion\":\"v1\"").contains("\"timeoutMillis\":3000");
        assertThat(v2Canonical).contains("\"queryVersion\":\"v2\"").contains("\"timeoutMillis\":10000");
        assertThat(v2Canonical.replace("\"queryVersion\":\"v2\"", "\"queryVersion\":\"v1\"")
                .replace("\"timeoutMillis\":10000", "\"timeoutMillis\":3000"))
                .isEqualTo(v1Canonical);
        assertThat(calculator.calculate(v1)).isEqualTo(V1_DIGEST);
        assertThat(calculator.calculate(v2)).isNotEqualTo(calculator.calculate(v1));
        assertThat(calculator.calculate(v2)).isEqualTo(calculator.calculate(PocReadModel.queryDefinitionV2()));
    }

    private static void assertSameQuerySemanticsExceptVersionAndTimeout(QueryDefinition v1, QueryDefinition v2) {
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
    }
}
