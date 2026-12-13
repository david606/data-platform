package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StorageProfileSpringConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(RegistryConfiguration.class);

    @Test
    void shouldBindAnExplicitProfileAndCreateTheRegistry() {
        contextRunner
                .withUserConfiguration(SingleReaderConfiguration.class)
                .withPropertyValues(
                        "platform.data-service.storage-profiles[0].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[0].storage-profile-id=cluster-a")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(StorageProfileProperties.class).getStorageProfiles())
                            .containsExactly(new StorageProfileProperties.Profile("DORIS", "cluster-a"));
                    assertThat(context.getBean(PhysicalReaderRegistry.class)).isNotNull();
                    assertThat(context.getBeansOfType(RoutedPhysicalReader.class)).hasSize(1);
                });
    }

    @Test
    void shouldAllowAnEmptyAllowListWithoutRegisteringAnyReader() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(StorageProfileProperties.class).getStorageProfiles()).isEmpty();
            assertThat(context.getBean(PhysicalReaderRegistry.class)).isNotNull();
            assertThat(context.getBeansOfType(RoutedPhysicalReader.class)).isEmpty();
            // MockPhysicalReader is a manually constructed test/development adapter, not a Spring default.
            assertThat(context.getBeansOfType(MockPhysicalReader.class)).isEmpty();
        });
    }

    @Test
    void shouldFailWhenAConfiguredProfileHasNoReader() {
        contextRunner
                .withPropertyValues(
                        "platform.data-service.storage-profiles[0].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[0].storage-profile-id=cluster-a")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("No PhysicalReader is registered");
                });
    }

    @Test
    void shouldFailWhenAReaderIsNotInTheAllowList() {
        contextRunner
                .withUserConfiguration(SingleReaderConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("undeclared Storage Profile");
                });
    }

    @Test
    void shouldFailWhenTheAllowListContainsDuplicateProfiles() {
        contextRunner
                .withUserConfiguration(SingleReaderConfiguration.class)
                .withPropertyValues(
                        "platform.data-service.storage-profiles[0].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[0].storage-profile-id=cluster-a",
                        "platform.data-service.storage-profiles[1].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[1].storage-profile-id=cluster-a")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("Duplicate configured Storage Profile");
                });
    }

    @Test
    void shouldFailWhenTwoReadersClaimTheSameProfile() {
        contextRunner
                .withUserConfiguration(DuplicateReaderConfiguration.class)
                .withPropertyValues(
                        "platform.data-service.storage-profiles[0].storage-engine=DORIS",
                        "platform.data-service.storage-profiles[0].storage-profile-id=cluster-a")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("More than one PhysicalReader");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StorageProfileProperties.class)
    @Import(PhysicalReaderRegistry.class)
    static class RegistryConfiguration {
    }

    @Configuration(proxyBeanMethods = false)
    static class SingleReaderConfiguration {
        @Bean
        RoutedPhysicalReader dorisReader() {
            return reader("DORIS", "cluster-a");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DuplicateReaderConfiguration {
        @Bean
        RoutedPhysicalReader firstDorisReader() {
            return reader("DORIS", "cluster-a");
        }

        @Bean
        RoutedPhysicalReader secondDorisReader() {
            return reader("DORIS", "cluster-a");
        }
    }

    private static RoutedPhysicalReader reader(String engine, String profileId) {
        return new RoutedPhysicalReader() {
            @Override
            public String storageEngine() {
                return engine;
            }

            @Override
            public String storageProfileId() {
                return profileId;
            }

            @Override
            public PhysicalReadResult read(QueryPlanner.LogicalQueryPlan plan, QueryExecutionDeadline deadline, QueryCancellationContext cancellationContext) {
                return new PhysicalReadResult(List.of(), 0);
            }
        };
    }
}
