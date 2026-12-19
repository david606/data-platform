package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PocReadModelTest {

    private static final String V1_DIGEST = "dffe6fef449d687d34d62c9e63b74a223050fc3bf7339080290c5e0b2da01f63";
    private static final String V1_SCHEMA_DIGEST = "c261af7c254ded9eb63ec2e2d22562c39d2b0463257463665bde693d73d57cb0";
    private static final String V1_CONTRACT_DIGEST = "6be4120aa4efc5f43d5a52ec6e875532da7190735d61c468749e8d5fc595dc88";
    private static final String V2_SCHEMA_DIGEST = "fbedd0a546d42914c3aba5c046c2b4e24c33a7e04d1b9df5a8f486df45dc991c";
    private static final String V2_CONTRACT_DIGEST = "8f99d8ef2e6f1ced6476f3085cc1bfd7a145c53a8ca93759d1dba8eb1e492006";
    private static final String V3_QUERY_DIGEST = "03c530c3ee97121ee20378f944dd324a528749faa7d782f6f25db94671dc148e";
    private static final String V2_DESCRIPTOR = String.join("\n",
            "worker-output-v2",
            "logicalObjectId|worker-output",
            "physicalObjectName|worker-output.json",
            "root|OBJECT",
            "rows|ARRAY|REQUIRED",
            "emptyRows|ALLOW",
            "row|OBJECT",
            "unknownFields|ALLOW",
            "encoding|UTF-8",
            "maxBytes|10485760",
            "field|field.order-id|orderId|order_id|STRING|NOT_NULL|NOT_BLANK");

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

    @Test
    void shouldKeepPublishedV1SchemaContractAndQueryIdentitiesUnchanged() {
        var contract = PocReadModel.datasetReadContract();
        var identity = contract.identity();

        assertThat(identity.datasetId()).isEqualTo("dataset.poc.orders");
        assertThat(identity.contractId()).isEqualTo("poc.worker-output");
        assertThat(identity.contractVersion()).isEqualTo("v1");
        assertThat(identity.schemaVersion()).isEqualTo("worker-output-v1");
        assertThat(contract.logicalObjects().getFirst().physicalMapping().schemaDigest())
                .isEqualTo(V1_SCHEMA_DIGEST);
        assertThat(identity.contractDigest()).isEqualTo(V1_CONTRACT_DIGEST);
        assertThat(contract.compatibility().statement())
                .isEqualTo("POC V1 只读取 Worker 模拟输出中的 order_id，不执行隐式类型转换。");
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();
        assertThat(calculator.calculate(PocReadModel.queryDefinition())).isEqualTo(V1_DIGEST);
        assertThat(PocReadModel.queryDefinition().executionLimits().timeoutMillis()).isEqualTo(3000);
        assertThat(PocReadModel.queryDefinitionV2().contractIdentity()).isEqualTo(identity);
        assertThat(PocReadModel.queryDefinitionV2().executionLimits().timeoutMillis()).isEqualTo(10_000);
    }

    @Test
    void shouldGenerateTheApprovedCanonicalV2SchemaDescriptor() {
        String descriptor = PocReadModel.workerOutputV2SchemaDescriptor();
        byte[] bytes = descriptor.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(descriptor).isEqualTo(V2_DESCRIPTOR);
        assertThat(bytes).hasSize(260);
        assertThat(descriptor).doesNotContain("\r").endsWith("NOT_BLANK");
        assertThat(descriptor.split("\n", -1)).hasSize(11);
        assertThat(bytes[0]).isNotEqualTo((byte) 0xEF); // no BOM
        assertThat(PocReadModel.workerOutputSchemaDigestV2()).isEqualTo(V2_SCHEMA_DIGEST);
        assertThat(sha256(bytes)).isEqualTo(V2_SCHEMA_DIGEST);
        assertThat(sha256((descriptor + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isNotEqualTo(V2_SCHEMA_DIGEST);
        assertThat(V2_SCHEMA_DIGEST).isNotEqualTo("6c668038a1d9c2feb6789ae4838af49fe8d04d00eb09501bb9a3df5b4c9e5dc7");
    }

    @Test
    void shouldBuildV2ContractThroughTheExistingDigestCalculatorWithSchemaDigestInPhysicalMapping() {
        var v1 = PocReadModel.datasetReadContract();
        var v2 = PocReadModel.datasetReadContractV2();
        var identity = v2.identity();

        assertThat(identity.datasetId()).isEqualTo("dataset.poc.orders");
        assertThat(identity.contractId()).isEqualTo("poc.worker-output");
        assertThat(identity.contractVersion()).isEqualTo("v2");
        assertThat(identity.schemaVersion()).isEqualTo("worker-output-v2");
        assertThat(v2.logicalObjects().getFirst().physicalMapping().schemaDigest()).isEqualTo(V2_SCHEMA_DIGEST);
        assertThat(identity.contractDigest()).isEqualTo(V2_CONTRACT_DIGEST);
        assertThat(identity.contractDigest()).isEqualTo(new DatasetReadContractDigestCalculator().calculate(v2));
        assertThat(identity.contractDigest()).isNotEqualTo(v1.identity().contractDigest());
        // v2 与 v1 共用同一份字段与物理映射，只有 schemaDigest 不同。
        assertThat(v2.logicalObjects().getFirst().fields()).isEqualTo(v1.logicalObjects().getFirst().fields());
        assertThat(v2.logicalObjects().getFirst().physicalMapping().fieldColumns())
                .isEqualTo(v1.logicalObjects().getFirst().physicalMapping().fieldColumns());
        assertThat(v2.logicalObjects().getFirst().physicalMapping().physicalObjectName())
                .isEqualTo(v1.logicalObjects().getFirst().physicalMapping().physicalObjectName());
        assertThat(v2.queryCapabilities()).isEqualTo(v1.queryCapabilities());
        assertThat(v2.compatibility().policy()).isEqualTo("STRICT");
    }

    @Test
    void shouldBindQueryV3ToTheV2ContractWithoutChangingV1OrV2() {
        QueryDefinition v1 = PocReadModel.queryDefinition();
        QueryDefinition v3 = PocReadModel.queryDefinitionV3();
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();

        assertThat(v3.queryId()).isEqualTo("orders.search");
        assertThat(v3.queryVersion()).isEqualTo("v3");
        assertThat(v3.contractIdentity()).isEqualTo(PocReadModel.datasetReadContractV2().identity());
        assertThat(v3.contractIdentity()).isNotEqualTo(v1.contractIdentity());
        assertThat(v3.executionLimits().timeoutMillis()).isEqualTo(10_000);
        assertThat(v3.logicalObjectId()).isEqualTo(v1.logicalObjectId());
        assertThat(v3.outputFieldIds()).isEqualTo(v1.outputFieldIds());
        assertThat(v3.pagePolicy()).isEqualTo(v1.pagePolicy());
        assertThat(calculator.calculate(v3)).isEqualTo(V3_QUERY_DIGEST);
        assertThat(calculator.calculate(v1)).isEqualTo(V1_DIGEST);
        assertThat(PocReadModel.queryDefinition()).isEqualTo(v1);
    }

    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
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
