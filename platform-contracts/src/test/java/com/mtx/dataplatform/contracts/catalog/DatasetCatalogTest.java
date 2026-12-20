package com.mtx.dataplatform.contracts.catalog;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputPocDatasetDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证数据集声明的发现、唯一性与一致性校验。
 *
 * <p>全部为纯内存测试：不访问数据库、不启动 Spring、不写文件。</p>
 */
class DatasetCatalogTest {

    @Test
    void shouldDiscoverAllCheckedInBusinessDatasetsThroughServiceLoader() {
        List<BusinessDatasetDefinition> definitions = BusinessDatasets.load();

        assertThat(definitions)
                .extracting(BusinessDatasetDefinition::datasetId)
                .contains(
                        PocReadModel.DATASET_ID,
                        OdsOrderPocReadModel.DATASET_ID,
                        com.mtx.dataplatform.contracts.poc.OdsOrderV2PocReadModel.DATASET_ID);

        DatasetCatalog catalog = new DatasetCatalog(definitions);
        assertThat(catalog.datasetIds()).contains(PocReadModel.DATASET_ID);
        // 既有 3 个数据集共 4 个契约版本（worker-output v1/v2、ods-order v1、ods-order-v2 v1）。
        assertThat(catalog.readContracts()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(catalog.queryDefinitions()).hasSizeGreaterThanOrEqualTo(5);
    }

    @Test
    void shouldExposeEveryDeclaredContractAsDraftWithVerifiedDigest() {
        DatasetCatalog catalog = new DatasetCatalog(List.of(
                new WorkerOutputPocDatasetDefinition(), new OdsOrderPocDatasetDefinition()));

        assertThat(catalog.readContracts()).isNotEmpty().allSatisfy(contract -> {
            assertThat(contract.status()).isEqualTo(DatasetReadContract.Status.DRAFT);
            assertThat(contract.identity().contractDigest())
                    .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract));
        });
    }

    @Test
    void shouldRejectTwoDefinitionsForTheSameDatasetId() {
        BusinessDatasetDefinition first = new WorkerOutputPocDatasetDefinition();
        BusinessDatasetDefinition duplicate = new BusinessDatasetDefinition() {
            @Override
            public String datasetId() {
                return PocReadModel.DATASET_ID;
            }

            @Override
            public List<DatasetReadContract> readContracts() {
                return List.of(PocReadModel.datasetReadContract());
            }

            @Override
            public List<QueryDefinition> queryDefinitions() {
                return List.of();
            }
        };

        assertThatThrownBy(() -> new DatasetCatalog(List.of(first, duplicate)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DUPLICATE_DATASET_DEFINITION:" + PocReadModel.DATASET_ID);
    }

    @Test
    void shouldRejectDuplicateContractVersionAcrossDefinitions() {
        // 同 datasetId 下重复声明同一契约版本：即使来自不同实现类也必须失败。
        BusinessDatasetDefinition duplicatedContract = new BusinessDatasetDefinition() {
            @Override
            public String datasetId() {
                return OdsOrderPocReadModel.DATASET_ID;
            }

            @Override
            public List<DatasetReadContract> readContracts() {
                return List.of(OdsOrderPocReadModel.datasetReadContract(),
                        OdsOrderPocReadModel.datasetReadContract());
            }

            @Override
            public List<QueryDefinition> queryDefinitions() {
                return List.of();
            }
        };

        assertThatThrownBy(() -> new DatasetCatalog(List.of(duplicatedContract)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DUPLICATE_DATASET_READ_CONTRACT:");
    }

    @Test
    void shouldRejectDefinitionWhoseContractBelongsToAnotherDataset() {
        BusinessDatasetDefinition mismatched = new BusinessDatasetDefinition() {
            @Override
            public String datasetId() {
                return "dataset.poc.mismatched";
            }

            @Override
            public List<DatasetReadContract> readContracts() {
                return List.of(OdsOrderPocReadModel.datasetReadContract());
            }

            @Override
            public List<QueryDefinition> queryDefinitions() {
                return List.of();
            }
        };

        assertThatThrownBy(() -> new DatasetCatalog(List.of(mismatched)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DATASET_DEFINITION_CONTRACT_DATASET_MISMATCH:dataset.poc.mismatched");
    }

    @Test
    void shouldRejectNonDraftContractBecausePublicationIsPlatformOwned() {
        DatasetReadContract draft = OdsOrderPocReadModel.datasetReadContract();
        DatasetReadContract published = new DatasetReadContract(
                draft.identity(),
                DatasetReadContract.Status.PUBLISHED,
                draft.digestProfile(),
                draft.logicalObjects(),
                draft.queryCapabilities(),
                draft.compatibility());

        BusinessDatasetDefinition definition = new BusinessDatasetDefinition() {
            @Override
            public String datasetId() {
                return OdsOrderPocReadModel.DATASET_ID;
            }

            @Override
            public List<DatasetReadContract> readContracts() {
                return List.of(published);
            }

            @Override
            public List<QueryDefinition> queryDefinitions() {
                return List.of();
            }
        };

        assertThatThrownBy(() -> new DatasetCatalog(List.of(definition)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("DATASET_DEFINITION_CONTRACT_MUST_BE_DRAFT:");
    }

    @Test
    void shouldRejectQueryBoundToAnUndeclaredContract() {
        QueryDefinition foreign = new QueryDefinition(
                "foreign.search",
                "v1",
                new DatasetReadContractIdentity("dataset.poc.foreign", "foreign", "v1", "schema-v1", "a".repeat(64)),
                "ods-order-poc",
                List.of("field.order-id"),
                List.of(), List.of(), List.of(),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0));

        BusinessDatasetDefinition definition = new BusinessDatasetDefinition() {
            @Override
            public String datasetId() {
                return OdsOrderPocReadModel.DATASET_ID;
            }

            @Override
            public List<DatasetReadContract> readContracts() {
                return List.of(OdsOrderPocReadModel.datasetReadContract());
            }

            @Override
            public List<QueryDefinition> queryDefinitions() {
                return List.of(foreign);
            }
        };

        assertThatThrownBy(() -> new DatasetCatalog(List.of(definition)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("QUERY_DEFINITION_BOUND_TO_UNKNOWN_CONTRACT:");
    }

    @Test
    void shouldExposeEmptyCatalogWhenNoDefinitionIsDeclared() {
        DatasetCatalog catalog = new DatasetCatalog(List.of());

        assertThat(catalog.datasetIds()).isEmpty();
        assertThat(catalog.readContracts()).isEmpty();
        assertThat(catalog.queryDefinitions()).isEmpty();
        assertThat(catalog.find("dataset.poc.unknown")).isNull();
    }
}
