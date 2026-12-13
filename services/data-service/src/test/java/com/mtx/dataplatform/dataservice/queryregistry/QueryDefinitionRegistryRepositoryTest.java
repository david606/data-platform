package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exercises immutable registration and exact-version resolution against the isolated MySQL test database. */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class QueryDefinitionRegistryRepositoryTest {

    @Autowired
    private QueryDefinitionRegistryRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Test
    void shouldUseTheSameConfiguredPoolWaitLimitForHikariAndRepositoryAdmission() {
        assertThat(dataSource).isInstanceOf(HikariDataSource.class);
        assertThat(((HikariDataSource) dataSource).getConnectionTimeout()).isEqualTo(1000L);
        assertThat(ReflectionTestUtils.getField(repository, "hikariConnectionTimeoutMillis"))
                .isEqualTo(1000L);
    }

    @Test
    void shouldRegisterNewVersionAndReturnSameRecordForIdenticalRetry() {
        QueryDefinition definition = definition("dataset." + UUID.randomUUID(), "v1", 100);

        QueryDefinitionRegistryRepository.RegistrationResult first = repository.register(definition);
        QueryDefinitionRegistryRepository.RegistrationResult retry = repository.register(definition);

        assertThat(first.created()).isTrue();
        assertThat(retry.created()).isFalse();
        assertThat(retry.definition().queryDigest()).isEqualTo(first.definition().queryDigest());
        assertThat(retry.definition().canonicalContent()).isEqualTo(first.definition().canonicalContent());
        assertThat(retry.definition().status())
                .isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.DRAFT);
    }

    @Test
    void shouldRejectDifferentContentForAnExistingVersionWithoutChangingStoredBody() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition original = definition(datasetId, "v1", 100);
        repository.register(original);

        QueryDefinition changed = definition(datasetId, "v1", 200);

        assertThatThrownBy(() -> repository.register(changed))
                .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionVersionConflictException.class);

        var stored = repository.findExact(datasetId, original.queryId(), original.queryVersion()).orElseThrow();
        assertThat(stored.queryDigest()).isEqualTo(
                new com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator().calculate(original));
    }

    @Test
    void shouldResolveOnlyTheRequestedExactVersion() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition v1 = definition(datasetId, "v1", 100);
        QueryDefinition v2 = definition(datasetId, "v2", 200);
        repository.register(v1);
        repository.register(v2);

        assertThat(repository.findExact(datasetId, "orders.search", "v1")).isPresent();
        assertThat(repository.findExact(datasetId, "orders.search", "v2")).isPresent();
        assertThat(repository.findExact(datasetId, "orders.search", "latest")).isEmpty();
    }

    @Test
    void shouldRejectBlankExactIdentityParts() {
        assertThatThrownBy(() -> repository.findExact(" ", "orders.search", "v1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("datasetId must not be blank");
    }


    @Test
    void shouldAdvanceOnlyTheThreeAllowedLifecycleTransitionsAndIncrementRevision() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition definition = definition(datasetId, "v1", 100);
        repository.register(definition);

        var published = repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);
        assertThat(published.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
        assertThat(published.stateRevision()).isEqualTo(1);
        assertThat(published.publishedAt()).isNotNull();

        var deprecated = repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED, 1);
        assertThat(deprecated.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED);
        assertThat(deprecated.stateRevision()).isEqualTo(2);
        assertThat(deprecated.deprecatedAt()).isNotNull();

        var retired = repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.RETIRED, 2);
        assertThat(retired.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.RETIRED);
        assertThat(retired.stateRevision()).isEqualTo(3);
        assertThat(retired.retiredAt()).isNotNull();
        assertThat(retired.canonicalContent()).isEqualTo(
                new com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator().canonicalContent(definition));
    }

    @Test
    void shouldRejectIllegalTransitionsAndStaleExpectedRevision() {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition definition = definition(datasetId, "v1", 100);
        repository.register(definition);

        assertThatThrownBy(() -> repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED, 0))
                .isInstanceOf(QueryDefinitionRegistryRepository.InvalidLifecycleTransitionException.class);

        repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);
        assertThatThrownBy(() -> repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                QueryDefinitionRegistryRepository.LifecycleStatus.DEPRECATED, 0))
                .isInstanceOf(QueryDefinitionRegistryRepository.LifecycleRevisionConflictException.class);

        var stored = repository.findExact(datasetId, definition.queryId(), "v1").orElseThrow();
        assertThat(stored.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
        assertThat(stored.stateRevision()).isEqualTo(1);
    }

    @Test
    void concurrentTransitionsWithSameExpectedRevisionMustHaveExactlyOneWinner() throws Exception {
        String datasetId = "dataset." + UUID.randomUUID();
        QueryDefinition definition = definition(datasetId, "v1", 100);
        repository.register(definition);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = executor.submit(() -> attemptPublish(datasetId, definition, ready, start));
            Future<Boolean> second = executor.submit(() -> attemptPublish(datasetId, definition, ready, start));
            ready.await();
            start.countDown();

            assertThat(first.get()).isNotEqualTo(second.get());
        }

        var stored = repository.findExact(datasetId, definition.queryId(), "v1").orElseThrow();
        assertThat(stored.status()).isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
        assertThat(stored.stateRevision()).isEqualTo(1);
    }

    @Test
    void shouldRejectBeforeWaitingWhenRemainingBudgetCannotCoverPoolWaitAndJdbcReserve() throws Exception {
        try (HikariDataSource pool = isolatedSingleConnectionPool();
             Connection heldConnection = pool.getConnection()) {
            QueryDefinitionRegistryRepository isolatedRepository = isolatedRepository(pool);
            QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(1400));

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> isolatedRepository.findExact(
                    "dataset", "query", "v1", deadline))
                    .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException.class);
            long elapsedMillis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();

            // 预算门禁必须在向 Hikari 借连接前拒绝，不能排队等待连接池的固定超时。
            assertThat(elapsedMillis).isLessThan(200);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
            assertThat(pool.getHikariPoolMXBean().getThreadsAwaitingConnection()).isZero();
        }
    }

    @Test
    void shouldRespectFixedHikariWaitLimitAndRecoverAfterConnectionIsReturned() throws Exception {
        try (HikariDataSource pool = isolatedSingleConnectionPool();
             Connection heldConnection = pool.getConnection()) {
            QueryDefinitionRegistryRepository isolatedRepository = isolatedRepository(pool);
            QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(5));

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> isolatedRepository.findExact(
                    "dataset", "query", "v1", deadline))
                    .isInstanceOf(org.springframework.dao.DataAccessResourceFailureException.class)
                    .isNotInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException.class);
            long elapsedMillis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();

            // Hikari 的等待上限是连接池固定配置；预算充足时，连接池耗尽仍应保留资源获取失败语义。
            assertThat(elapsedMillis).isBetween(350L, 2500L);
            assertThat(deadline.isExpired()).isFalse();
            assertThat(pool.getHikariPoolMXBean().getThreadsAwaitingConnection()).isZero();

            heldConnection.close();
            Optional<QueryDefinitionRegistryRepository.StoredQueryDefinition> recovered =
                    isolatedRepository.findExact("dataset", "query", "v1",
                            QueryExecutionDeadline.start(Duration.ofSeconds(5)));
            assertThat(recovered).isEmpty();
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }

    private HikariDataSource isolatedSingleConnectionPool() {
        HikariDataSource configuredPool = (HikariDataSource) dataSource;
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(configuredPool.getJdbcUrl());
        config.setUsername(configuredPool.getUsername());
        config.setPassword(configuredPool.getPassword());
        config.setDriverClassName(configuredPool.getDriverClassName());
        config.setPoolName("query-definition-deadline-test-" + UUID.randomUUID());
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(500);
        config.setValidationTimeout(1000);
        return new HikariDataSource(config);
    }

    private static QueryDefinitionRegistryRepository isolatedRepository(HikariDataSource pool) {
        QueryDefinitionRegistryRepository isolatedRepository = new QueryDefinitionRegistryRepository(
                new JdbcTemplate(pool), new DataSourceTransactionManager(pool));
        ReflectionTestUtils.setField(isolatedRepository, "hikariConnectionTimeoutMillis", 500L);
        return isolatedRepository;
    }

    private boolean attemptPublish(
            String datasetId, QueryDefinition definition, CountDownLatch ready, CountDownLatch start
    ) throws InterruptedException {
        ready.countDown();
        start.await();
        try {
            repository.transitionLifecycle(datasetId, definition.queryId(), "v1",
                    QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);
            return true;
        } catch (QueryDefinitionRegistryRepository.LifecycleRevisionConflictException exception) {
            return false;
        }
    }

    private static QueryDefinition definition(String datasetId, String version, int maxPageSize) {
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                datasetId, "orders-read", "contract-v1", "schema-v1", "a".repeat(64));
        return new QueryDefinition(
                "orders.search", version, identity, "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId", FieldDefinition.LogicalType.STRING, false, 64, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        "by-order", "field.order-id", QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(new QueryDefinition.SortTemplate(
                        "by-order-id", "field.order-id", QueryDefinition.SortDirection.ASC)),
                new QueryDefinition.PagePolicy(20, maxPageSize),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 1));
    }
}
