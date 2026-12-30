package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderReadModel;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryReadModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.poc.bootstrap.enabled=true"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OdsTaobaoRefundFoodQueryDefinitionBootstrapIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private QueryDefinitionRegistryRepository registry;

    private static JdbcTemplate staticJdbcTemplate;

    @Autowired
    void captureJdbcTemplate(JdbcTemplate jdbcTemplate) {
        staticJdbcTemplate = jdbcTemplate;
    }

    @Test
    @Order(1)
    void shouldPublishRefundQueryV2WithoutChangingOrderHeaderQuery() {
        QueryDefinition refund = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        QueryDefinition orderHeader = DwdTaobaoShangouOrderHeaderReadModel.queryDefinition();

        assertThat(refund.queryVersion()).isEqualTo("v2");
        assertThat(refund.contractIdentity().contractVersion()).isEqualTo("v2");
        assertPublished(refund);
        assertPublished(orderHeader);
    }

    @Test
    @Order(2)
    void shouldBeIdempotentOnRepeatedRegistration() {
        QueryDefinition definition = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        var first = registry.register(definition);
        var second = registry.register(definition);

        assertThat(first.created()).isFalse();
        assertThat(second.created()).isFalse();
        assertThat(registry.findExact(
                definition.contractIdentity().datasetId(),
                definition.queryId(),
                definition.queryVersion()).orElseThrow().status())
                .isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
    }

    @Test
    @Order(3)
    void shouldRejectDifferentContentForExistingVersionWithoutChangingStoredBody() {
        QueryDefinition original = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        QueryDefinition changed = new QueryDefinition(
                original.queryId(),
                original.queryVersion(),
                original.contractIdentity(),
                original.logicalObjectId(),
                original.outputFieldIds(),
                original.parameters(),
                original.filterTemplates(),
                original.sortTemplates(),
                original.pagePolicy(),
                new QueryDefinition.ExecutionLimits(100, 3000, 1, 0)
        );

        assertThatThrownBy(() -> registry.register(changed))
                .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionVersionConflictException.class);

        var stored = registry.findExact(
                original.contractIdentity().datasetId(),
                original.queryId(),
                original.queryVersion()).orElseThrow();
        assertThat(stored.queryDigest()).isEqualTo(
                new QueryDefinitionDigestCalculator().calculate(original));
        assertThat(stored.canonicalContent()).contains("\"timeoutMillis\":10000");
    }

    private void assertPublished(QueryDefinition definition) {
        var stored = registry.findExact(
                definition.contractIdentity().datasetId(),
                definition.queryId(),
                definition.queryVersion()).orElseThrow();
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();
        assertThat(stored.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
        assertThat(stored.queryDigest()).isEqualTo(calculator.calculate(definition));
        assertThat(stored.canonicalContent()).isEqualTo(calculator.canonicalContent(definition));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status
                FROM query_definition_version
                WHERE dataset_id = ? AND query_id = ? AND query_version = ?
                """, String.class,
                definition.contractIdentity().datasetId(), definition.queryId(), definition.queryVersion()))
                .isEqualTo("PUBLISHED");
    }

    @AfterAll
    static void cleanRefundQueryFixture() {
        if (staticJdbcTemplate == null) {
            return;
        }
        QueryDefinition definition = OdsTaobaoRefundFoodQueryReadModel.queryDefinition();
        staticJdbcTemplate.update("""
                DELETE FROM query_definition_version
                WHERE dataset_id = ? AND query_id = ? AND query_version = ?
                """,
                definition.contractIdentity().datasetId(), definition.queryId(), definition.queryVersion());
        staticJdbcTemplate.update("""
                DELETE FROM query_definition
                WHERE dataset_id = ? AND query_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM query_definition_version
                      WHERE dataset_id = ? AND query_id = ?
                  )
                """,
                definition.contractIdentity().datasetId(), definition.queryId(),
                definition.contractIdentity().datasetId(), definition.queryId());
    }
}
