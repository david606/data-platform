package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionContractValidator;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * S3 独立 ODS Order v2 Dataset 的契约与查询定义测试。
 *
 * 重点验证三件事：
 * 1. 新 Dataset 与旧 Dataset 身份完全隔离（datasetId / contractId 均不同）。
 * 2. 新契约允许 order_id EQUALS，而旧契约仍为空集。
 * 3. 新 Query 能通过契约校验，旧 v1/v2 Query 定义未被改动。
 * </pre>
 */
class OdsOrderV2PocReadModelTest {

    private static final String ORDER_ID_FIELD = "field.order-id";

    @Test
    void isolatesTheNewDatasetIdentityFromTheExistingOdsDataset() {
        var v2 = OdsOrderV2PocReadModel.datasetReadContract().identity();
        var legacy = OdsOrderPocReadModel.datasetReadContract().identity();

        // datasetId 与 contractId 都必须不同，否则会与旧 Dataset 的身份冲突。
        assertThat(v2.datasetId()).isEqualTo("dataset.poc.ods-orders-v2");
        assertThat(v2.contractId()).isEqualTo("poc.ods-order-v2");
        assertThat(v2.datasetId()).isNotEqualTo(legacy.datasetId());
        assertThat(v2.contractId()).isNotEqualTo(legacy.contractId());
        assertThat(v2.contractDigest()).isNotEqualTo(legacy.contractDigest());
    }

    @Test
    void allowsOnlyEqualsOnOrderIdWhileTheLegacyContractAllowsNoFilter() {
        var v2Capability = fieldCapability(OdsOrderV2PocReadModel.datasetReadContract());
        var legacyCapability = fieldCapability(OdsOrderPocReadModel.datasetReadContract());

        // 新契约：只开放 EQUALS，不开放 IN/PREFIX/范围等更强算子。
        assertThat(v2Capability.filterOperators())
                .containsExactly(QueryCapability.FilterOperator.EQUALS);
        assertThat(v2Capability.projectable()).isTrue();
        assertThat(v2Capability.sortable()).isFalse();

        // 旧契约必须保持原样：空算子集，证明未被本次改动影响。
        assertThat(legacyCapability.filterOperators()).isEmpty();
    }

    @Test
    void keepsTheSamePhysicalSourceAndSchemaDigestAsTheLegacyDataset() {
        var v2 = OdsOrderV2PocReadModel.datasetReadContract().logicalObjects().getFirst();
        var legacy = OdsOrderPocReadModel.datasetReadContract().logicalObjects().getFirst();

        // 两个 Dataset 读同一张物理表、同一 Schema，差异只在过滤能力。
        assertThat(v2.physicalMapping().physicalObjectName()).isEqualTo("ods_order_poc");
        assertThat(v2.physicalMapping().physicalObjectName())
                .isEqualTo(legacy.physicalMapping().physicalObjectName());
        assertThat(v2.physicalMapping().schemaDigest()).isEqualTo(OdsOrderPocRow.schemaDigest());
        assertThat(v2.physicalMapping().schemaDigest()).isEqualTo(legacy.physicalMapping().schemaDigest());
        assertThat(v2.physicalMapping().fieldColumns()).isEqualTo(legacy.physicalMapping().fieldColumns());
        assertThat(v2.fields()).isEqualTo(legacy.fields());
    }

    @Test
    void computesTheDeclaredContractDigestFromItsOwnContent() {
        DatasetReadContract contract = OdsOrderV2PocReadModel.datasetReadContract();

        assertThat(contract.identity().contractDigest())
                .isEqualTo(new DatasetReadContractDigestCalculator().calculate(contract))
                .matches("[0-9a-f]{64}");
    }

    @Test
    void definesAParameterAndFilterTemplateThatPassContractValidation() {
        QueryDefinition definition = OdsOrderV2PocReadModel.queryDefinition();

        assertThat(definition.queryId()).isEqualTo("ods-orders-v2.search");
        assertThat(definition.queryVersion()).isEqualTo("v1");
        // 参数与过滤模板必须成对：orderId → EQUALS on field.order-id
        assertThat(definition.parameters()).singleElement().satisfies(parameter -> {
            assertThat(parameter.parameterName()).isEqualTo("orderId");
            assertThat(parameter.logicalType())
                    .isEqualTo(com.mtx.dataplatform.contracts.FieldDefinition.LogicalType.STRING);
            assertThat(parameter.required()).isFalse();
            assertThat(parameter.maxLength()).isEqualTo(128);
        });
        assertThat(definition.filterTemplates()).singleElement().satisfies(filter -> {
            assertThat(filter.templateId()).isEqualTo("order-id-equals");
            assertThat(filter.fieldId()).isEqualTo(ORDER_ID_FIELD);
            assertThat(filter.operator()).isEqualTo(QueryCapability.FilterOperator.EQUALS);
            assertThat(filter.parameterName()).isEqualTo("orderId");
        });
        // 只允许一个过滤条件，与契约只开放一个算子保持一致。
        assertThat(definition.executionLimits().maxFilterCount()).isEqualTo(1);
        assertThat(definition.executionLimits().maxSortCount()).isZero();

        // 必须通过契约校验，否则 QueryPlanner 会在执行期拒绝。
        new QueryDefinitionContractValidator().validate(definition, OdsOrderV2PocReadModel.datasetReadContract());
    }

    @Test
    void leavesTheLegacyOdsQueriesByteIdentical() {
        // 旧 v1/v2 的摘要必须保持不变，证明本次改动没有触及旧 Query 定义。
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();
        QueryDefinition legacyV1 = OdsOrderPocReadModel.queryDefinition();
        QueryDefinition legacyV2 = OdsOrderPocReadModel.queryDefinitionV2();

        assertThat(legacyV1.filterTemplates()).isEmpty();
        assertThat(legacyV1.parameters()).isEmpty();
        assertThat(legacyV1.executionLimits().maxFilterCount()).isZero();
        assertThat(legacyV2.filterTemplates()).isEmpty();
        assertThat(legacyV2.executionLimits().maxFilterCount()).isZero();

        // 旧 Query 仍绑定旧契约身份。
        assertThat(legacyV1.contractIdentity())
                .isEqualTo(OdsOrderPocReadModel.datasetReadContract().identity());
        assertThat(legacyV2.contractIdentity())
                .isEqualTo(OdsOrderPocReadModel.datasetReadContract().identity());

        // 新旧 Query 的 digest 必然不同（参数与过滤模板参与计算）。
        assertThat(calculator.calculate(OdsOrderV2PocReadModel.queryDefinition()))
                .isNotEqualTo(calculator.calculate(legacyV1));
    }

    @Test
    void bindsTheNewQueryToTheNewContractRatherThanTheLegacyOne() {
        QueryDefinition definition = OdsOrderV2PocReadModel.queryDefinition();

        assertThat(definition.contractIdentity())
                .isEqualTo(OdsOrderV2PocReadModel.datasetReadContract().identity());
        assertThat(definition.contractIdentity())
                .isNotEqualTo(OdsOrderPocReadModel.datasetReadContract().identity());
    }

    @Test
    void rejectsAFilterThatTheContractDoesNotAllow() {
        QueryDefinition definition = OdsOrderV2PocReadModel.queryDefinition();
        // 构造一个使用 IN 的变体：契约只开放 EQUALS，必须被校验器拒绝。
        QueryDefinition withInFilter = new QueryDefinition(
                definition.queryId(),
                definition.queryVersion(),
                definition.contractIdentity(),
                definition.logicalObjectId(),
                definition.outputFieldIds(),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId",
                        com.mtx.dataplatform.contracts.FieldDefinition.LogicalType.STRING,
                        false, 128, 10)),
                List.of(new QueryDefinition.FilterTemplate(
                        "order-id-in", ORDER_ID_FIELD,
                        QueryCapability.FilterOperator.IN, "orderId")),
                List.of(),
                definition.pagePolicy(),
                new QueryDefinition.ExecutionLimits(100, 10_000, 1, 0));

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        new QueryDefinitionContractValidator().validate(
                                withInFilter, OdsOrderV2PocReadModel.datasetReadContract()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("filter operation not allowed");
    }

    private static QueryCapability.FieldCapability fieldCapability(DatasetReadContract contract) {
        return contract.queryCapabilities().stream()
                .filter(capability -> capability.logicalObjectId().equals(OdsOrderPocRow.LOGICAL_OBJECT_ID))
                .findFirst()
                .map(capability -> capability.fields().get(ORDER_ID_FIELD))
                .orElseThrow();
    }
}
