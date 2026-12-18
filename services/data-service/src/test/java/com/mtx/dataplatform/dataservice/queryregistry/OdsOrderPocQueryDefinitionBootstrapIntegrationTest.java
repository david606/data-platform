package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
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
class OdsOrderPocQueryDefinitionBootstrapIntegrationTest {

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
    void shouldPublishOdsOrderQueryAndKeepWorkerOutputQuery() {
        assertThat(OdsOrderPocReadModel.DATASET_ID).isNotEqualTo(PocReadModel.DATASET_ID);
        assertThat(statusOf(OdsOrderPocReadModel.QUERY_ID)).isEqualTo("PUBLISHED");
        assertThat(statusOf(PocReadModel.QUERY_ID)).isEqualTo("PUBLISHED");
        assertThat(datasetIdOf(OdsOrderPocReadModel.QUERY_ID)).isEqualTo(OdsOrderPocReadModel.DATASET_ID);
        assertThat(datasetIdOf(PocReadModel.QUERY_ID)).isEqualTo(PocReadModel.DATASET_ID);
    }

    @Test
    @Order(2)
    void shouldBeIdempotentOnRepeatedRegistration() {
        var definition = OdsOrderPocReadModel.queryDefinition();
        var first = registry.register(definition);
        var second = registry.register(definition);

        assertThat(first.created()).isFalse();
        assertThat(second.created()).isFalse();
        assertThat(registry.findExact(
                definition.contractIdentity().datasetId(),
                definition.queryId(),
                definition.queryVersion(),
                QueryExecutionDeadlineFixture.fiveSeconds()
        )).get()
                .extracting(QueryDefinitionRegistryRepository.StoredQueryDefinition::status)
                .isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
    }

    @Test
    @Order(3)
    void shouldNotReviveDeprecatedQueryDefinition() {
        var definition = OdsOrderPocReadModel.queryDefinition();
        var stored = registry.register(definition).definition();
        if (stored.status() == QueryDefinitionRegistryRepository.LifecycleStatus.DRAFT) {
            registry.transitionLifecycle(
                    stored.datasetId(), stored.queryId(), stored.queryVersion(),
                    QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED,
                    stored.stateRevision());
            stored = registry.register(definition).definition();
        }
        registry.transitionLifecycle(
                stored.datasetId(), stored.queryId(), stored.queryVersion(),
                QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED,
                stored.stateRevision());
        final var deprecated = registry.register(definition).definition();

        assertThat(deprecated.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED);
        assertThatThrownBy(() -> registry.transitionLifecycle(
                deprecated.datasetId(), deprecated.queryId(), deprecated.queryVersion(),
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED,
                deprecated.stateRevision()))
                .isInstanceOf(QueryDefinitionRegistryRepository.InvalidLifecycleTransitionException.class);
    }

    private String statusOf(String queryId) {
        return jdbcTemplate.queryForObject("""
                SELECT status
                FROM query_definition_version
                WHERE dataset_id = ? AND query_id = ? AND query_version = ?
                """, String.class,
                datasetIdFor(queryId), queryId, queryVersionFor(queryId));
    }

    private String datasetIdOf(String queryId) {
        return jdbcTemplate.queryForObject("""
                SELECT dataset_id
                FROM query_definition_version
                WHERE dataset_id IN (?, ?) AND query_id = ? AND query_version = ?
                """, String.class,
                OdsOrderPocReadModel.DATASET_ID, PocReadModel.DATASET_ID, queryId, queryVersionFor(queryId));
    }

    private static String datasetIdFor(String queryId) {
        return OdsOrderPocReadModel.QUERY_ID.equals(queryId)
                ? OdsOrderPocReadModel.DATASET_ID
                : PocReadModel.DATASET_ID;
    }

    private static String queryVersionFor(String queryId) {
        return OdsOrderPocReadModel.QUERY_ID.equals(queryId)
                ? OdsOrderPocReadModel.QUERY_VERSION
                : PocReadModel.QUERY_VERSION;
    }

    @AfterAll
    static void cleanOdsQueryFixture() {
        if (staticJdbcTemplate == null) {
            return;
        }
        staticJdbcTemplate.update("""
                DELETE FROM query_definition_version
                WHERE dataset_id = ? AND query_id = ? AND query_version = ?
                """,
                OdsOrderPocReadModel.DATASET_ID,
                OdsOrderPocReadModel.QUERY_ID,
                OdsOrderPocReadModel.QUERY_VERSION);
        staticJdbcTemplate.update("""
                DELETE FROM query_definition
                WHERE dataset_id = ? AND query_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM query_definition_version
                      WHERE dataset_id = ? AND query_id = ?
                  )
                """,
                OdsOrderPocReadModel.DATASET_ID,
                OdsOrderPocReadModel.QUERY_ID,
                OdsOrderPocReadModel.DATASET_ID,
                OdsOrderPocReadModel.QUERY_ID);
    }

    /**
     * Minimal deadline helper to avoid pulling query-execution types into registry tests.
     */
    private static final class QueryExecutionDeadlineFixture {
        private QueryExecutionDeadlineFixture() {
        }

        static com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline fiveSeconds() {
            return com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline.start(
                    java.time.Duration.ofSeconds(5));
        }
    }
}