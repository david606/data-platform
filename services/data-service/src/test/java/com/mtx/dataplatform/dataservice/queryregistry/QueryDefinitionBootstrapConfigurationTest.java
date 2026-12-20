package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition;
import com.mtx.dataplatform.contracts.catalog.DatasetCatalog;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocDatasetDefinition;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.OdsOrderV2PocDatasetDefinition;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputPocDatasetDefinition;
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
 * 不连接数据库。验证 Query Definition Bootstrap 在开关关闭时不装配，开启时按数据集声明
 * 统一登记并发布全部精确版本。
 *
 * <p>本测试只注入 {@link DatasetCatalog}，不依赖 classpath 上的 ServiceLoader 内容，
 * 因此新增业务数据集不会改变本测试的期望值。</p>
 */
class QueryDefinitionBootstrapConfigurationTest {

    private static final List<BusinessDatasetDefinition> DEFINITIONS = List.of(
            new WorkerOutputPocDatasetDefinition(),
            new OdsOrderPocDatasetDefinition(),
            new OdsOrderV2PocDatasetDefinition());

    @Test
    void shouldNotRegisterDefinitionsWhenBootstrapIsDisabled() {
        RecordingRegistry registry = new RecordingRegistry(false);
        contextRunner(registry).run(context -> {
            assertThat(context).doesNotHaveBean(QueryDefinitionBootstrapConfiguration.class);
            assertThat(context).doesNotHaveBean(ApplicationRunner.class);
            assertThat(registry.registered()).isEmpty();
            assertThat(registry.publishedVersions()).isEmpty();
        });
    }

    @Test
    void shouldRegisterAndPublishEveryDeclaredQueryDefinitionWhenBootstrapIsEnabled() throws Exception {
        RecordingRegistry registry = new RecordingRegistry(false);
        contextRunner(registry).withPropertyValues("platform.poc.bootstrap.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(QueryDefinitionBootstrapConfiguration.class);
            runBootstrap(context.getBean("registerDeclaredQueryDefinitions", ApplicationRunner.class));
        });

        assertThat(registry.registered()).containsExactly(
                PocReadModel.queryDefinition(),
                PocReadModel.queryDefinitionV2(),
                PocReadModel.queryDefinitionV3(),
                OdsOrderPocReadModel.queryDefinition(),
                OdsOrderPocReadModel.queryDefinitionV2(),
                com.mtx.dataplatform.contracts.poc.OdsOrderV2PocReadModel.queryDefinition());
        assertThat(registry.publishedVersions()).containsExactly("v1", "v2", "v3", "v1", "v2", "v1");
    }

    @Test
    void shouldNotRepublishAlreadyPublishedVersionsButStillRegisterLaterOnes() throws Exception {
        RecordingRegistry registry = new RecordingRegistry(true);
        contextRunner(registry).withPropertyValues("platform.poc.bootstrap.enabled=true").run(context -> {
            runBootstrap(context.getBean("registerDeclaredQueryDefinitions", ApplicationRunner.class));
        });

        // 假 Registry 把「所有 v1 查询」视为已发布：worker-output v1、ods-orders v1、ods-orders-v2 v1
        // 因此这些版本不再发布；其余版本仍按精确版本继续登记并发布。
        assertThat(registry.registered()).hasSize(6);
        assertThat(registry.publishedVersions()).containsExactly("v2", "v3", "v2");
    }

    private static ApplicationContextRunner contextRunner(QueryDefinitionRegistryRepository registry) {
        return new ApplicationContextRunner()
                .withBean(QueryDefinitionRegistryRepository.class, () -> registry)
                .withBean(DatasetCatalog.class, () -> new DatasetCatalog(DEFINITIONS))
                .withUserConfiguration(QueryDefinitionBootstrapConfiguration.class);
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
        return DEFINITIONS.stream()
                .flatMap(definition -> definition.queryDefinitions().stream())
                .filter(query -> query.contractIdentity().datasetId().equals(datasetId))
                .filter(query -> query.queryId().equals(queryId))
                .filter(query -> query.queryVersion().equals(queryVersion))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "unknown query definition: " + datasetId + "/" + queryId + "/" + queryVersion));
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
