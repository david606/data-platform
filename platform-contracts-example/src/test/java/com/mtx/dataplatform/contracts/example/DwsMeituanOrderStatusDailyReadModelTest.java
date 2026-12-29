package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 锁定 DWS 读契约与查询版本必须一起钉在 v2。
 *
 * <p>E5-03 修订 Compatibility 文本后 Digest 变化，契约升到 v2，查询必须同升。
 * 用 query v1（仍绑定历史 contract v1 Digest）去打当前 Pointer 会得到
 * {@code PUBLISHED_CONTRACT_BINDING_CONFLICT}，这不是字段映射错误。</p>
 */
class DwsMeituanOrderStatusDailyReadModelTest {

    @Test
    void catalogExposesOnlyQueryV2BoundToContractV2() {
        DatasetReadContract contract = DwsMeituanOrderStatusDailyReadModel.datasetReadContract();
        QueryDefinition query = DwsMeituanOrderStatusDailyReadModel.queryDefinition();
        DatasetCatalog catalog = new DatasetCatalog(List.of(new DwsMeituanOrderStatusDailyDatasetDefinition()));

        assertThat(contract.identity().contractVersion()).isEqualTo("v2");
        assertThat(query.queryVersion()).isEqualTo("v2");
        assertThat(query.contractIdentity()).isEqualTo(contract.identity());
        assertThat(query.contractIdentity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        new QueryDefinitionContractValidator().validate(query, contract);

        assertThat(catalog.queryDefinitions()).hasSize(1);
        assertThat(catalog.queryDefinitions().getFirst().queryVersion()).isEqualTo("v2");
        assertThat(catalog.readContracts()).hasSize(1);
        assertThat(catalog.readContracts().getFirst().identity().contractVersion()).isEqualTo("v2");
        assertThat(catalog.queryDefinitions())
                .noneMatch(definition -> "v1".equals(definition.queryVersion()));
    }

    @Test
    void physicalSchemaDigestMatchesWriterRowAndExcludesClaimColumnsFromReadFields() {
        DatasetReadContract contract = DwsMeituanOrderStatusDailyReadModel.datasetReadContract();
        var mapping = contract.logicalObjects().getFirst().physicalMapping();

        assertThat(mapping.physicalObjectName()).isEqualTo(DwsMeituanOrderStatusDailyRow.TABLE);
        assertThat(mapping.schemaDigest()).isEqualTo(DwsMeituanOrderStatusDailyRow.schemaDigest());
        assertThat(contract.logicalObjects().getFirst().fields())
                .extracting(FieldDefinition::fieldId)
                .doesNotContain("field.task-id", "field.attempt-id", "field.fencing-token", "field.claim-generation");
        assertThat(DwsMeituanOrderStatusDailyReadModel.queryDefinition().outputFieldIds())
                .containsExactlyInAnyOrderElementsOf(contract.logicalObjects().getFirst().fields()
                        .stream().map(FieldDefinition::fieldId).toList());
    }
}
