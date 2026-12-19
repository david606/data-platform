package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 不连接数据库。验证 POC Query Definition Bootstrap 在开关关闭时不装配，
 * 开启时按精确版本分别登记 v1、v2 与绑定 Worker Output v2 契约的 v3。
 */
class PocQueryDefinitionBootstrapConfigurationTest {

    @Test
    void shouldNotRegisterDefinitionsWhenBootstrapIsDisabled() {
        RecordingRegistry registry = new RecordingRegistry(false);
        contextRunner(registry).run(context -> {
            assertThat(context).doesNotHaveBean(PocQueryDefinitionBootstrapConfiguration.class);
            assertThat(context).doesNotHaveBean(OdsOrderPocQueryDefinitionBootstrapConfiguration.class);
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
            assertThat(registry.registered()).isEmpty();
            assertThat(registry.publishedVersions()).isEmpty();
        });
    }

    @Test
    void shouldRegisterAndPublishV1V2AndV3WhenBootstrapIsEnabled() throws Exception {
        RecordingRegistry registry = new RecordingRegistry(false);
        contextRunner(registry).withPropertyValues("platform.poc.bootstrap.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(PocQueryDefinitionBootstrapConfiguration.class);
            assertThat(context).hasSingleBean(OdsOrderPocQueryDefinitionBootstrapConfiguration.class);
            runBootstrap(context.getBean("registerPocQueryDefinition", ApplicationRunner.class));
            runBootstrap(context.getBean("registerOdsOrderPocQueryDefinition", ApplicationRunner.class));
        });

        assertThat(registry.registered()).containsExactly(
                PocReadModel.queryDefinition(),
                PocReadModel.queryDefinitionV2(),
                PocReadModel.queryDefinitionV3(),
                OdsOrderPocReadModel.queryDefinition(),
                OdsOrderPocReadModel.queryDefinitionV2());
        assertThat(registry.publishedVersions()).containsExactly("v1", "v2", "v3", "v1", "v2");
    }

    @Test
    void shouldStillRegisterV2WhenV1IsAlreadyPublished() throws Exception {
        RecordingRegistry registry = new RecordingRegistry(true);
        contextRunner(registry).withPropertyValues("platform.poc.bootstrap.enabled=true").run(context -> {
            runBootstrap(context.getBean("registerPocQueryDefinition", ApplicationRunner.class));
            runBootstrap(context.getBean("registerOdsOrderPocQueryDefinition", ApplicationRunner.class));
        });

        assertThat(registry.registered()).containsExactly(
                PocReadModel.queryDefinition(),
                PocReadModel.queryDefinitionV2(),
                PocReadModel.queryDefinitionV3(),
                OdsOrderPocReadModel.queryDefinition(),
                OdsOrderPocReadModel.queryDefinitionV2());
        assertThat(registry.publishedVersions()).containsExactly("v2", "v3", "v2");
    }

    private static ApplicationContextRunner contextRunner(QueryDefinitionRegistryRepository registry) {
        return new ApplicationContextRunner()
                .withBean(QueryDefinitionRegistryRepository.class, () -> registry)
                .withUserConfiguration(
                        PocQueryDefinitionBootstrapConfiguration.class,
                        OdsOrderPocQueryDefinitionBootstrapConfiguration.class);
    }

    private static void runBootstrap(ApplicationRunner runner) throws Exception {
        runner.run(new DefaultApplicationArguments());
    }

    /**
     * 仅记录登记与发布调用，不访问真实数据库。
     */
    private static final class RecordingRegistry extends QueryDefinitionRegistryRepository {
        private final boolean v1AlreadyPublished;
        private final List<QueryDefinition> registered = new ArrayList<>();
        private final List<String> publishedVersions = new ArrayList<>();

        private RecordingRegistry(boolean v1AlreadyPublished) {
            super(new JdbcTemplate(unusedDataSource()), new DataSourceTransactionManager(unusedDataSource()));
            this.v1AlreadyPublished = v1AlreadyPublished;
        }

        @Override
        public RegistrationResult register(QueryDefinition definition) {
            registered.add(definition);
            boolean alreadyPublished = v1AlreadyPublished && "v1".equals(definition.queryVersion());
            return new RegistrationResult(
                    !alreadyPublished,
                    stored(
                            definition,
                            alreadyPublished ? LifecycleStatus.PUBLISHED : LifecycleStatus.DRAFT,
                            alreadyPublished ? 1L : 0L));
        }

        @Override
        public StoredQueryDefinition transitionLifecycle(
                String datasetId,
                String queryId,
                String queryVersion,
                LifecycleStatus targetStatus,
                long expectedStateRevision
        ) {
            publishedVersions.add(queryVersion);
            return stored(definitionOf(datasetId, queryId, queryVersion), targetStatus, expectedStateRevision + 1);
        }

        private List<QueryDefinition> registered() {
            return List.copyOf(registered);
        }

        private List<String> publishedVersions() {
            return List.copyOf(publishedVersions);
        }
    }

    private static QueryDefinition definitionOf(String datasetId, String queryId, String queryVersion) {
        if (PocReadModel.DATASET_ID.equals(datasetId) && PocReadModel.QUERY_ID.equals(queryId)) {
            return PocReadModel.QUERY_VERSION_V2.equals(queryVersion)
                    ? PocReadModel.queryDefinitionV2()
                    : PocReadModel.queryDefinition();
        }
        return OdsOrderPocReadModel.QUERY_VERSION_V2.equals(queryVersion)
                ? OdsOrderPocReadModel.queryDefinitionV2()
                : OdsOrderPocReadModel.queryDefinition();
    }

    private static QueryDefinitionRegistryRepository.StoredQueryDefinition stored(
            QueryDefinition definition,
            QueryDefinitionRegistryRepository.LifecycleStatus status,
            long stateRevision
    ) {
        QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();
        var identity = definition.contractIdentity();
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 0, 0);
        return new QueryDefinitionRegistryRepository.StoredQueryDefinition(
                identity.datasetId(),
                definition.queryId(),
                definition.queryVersion(),
                QueryDefinitionDigestCalculator.PROFILE,
                calculator.calculate(definition),
                calculator.canonicalContent(definition),
                identity.contractId(),
                identity.contractVersion(),
                identity.schemaVersion(),
                identity.contractDigest(),
                status,
                stateRevision,
                now,
                now,
                status == QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED ? now : null,
                null,
                null
        );
    }

    private static DataSource unusedDataSource() {
        return new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                throw new SQLException("Bootstrap unit test must not open a database connection");
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                throw new SQLException("Bootstrap unit test must not open a database connection");
            }
        };
    }
}
