package com.mtx.dataplatform.dataservice.queryexecution;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证查询前置保护时长的默认值及配置边界。 */
class QueryExecutionTimeoutPropertiesTest {

    @Test
    void shouldUseThirtySecondDefault() {
        assertThat(new QueryExecutionTimeoutProperties().getMaxRequestDuration())
                .isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    void shouldAcceptInclusiveDurationBounds() {
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();

        properties.setMaxRequestDuration(Duration.ofSeconds(1));
        assertThat(properties.getMaxRequestDuration()).isEqualTo(Duration.ofSeconds(1));

        properties.setMaxRequestDuration(Duration.ofSeconds(120));
        assertThat(properties.getMaxRequestDuration()).isEqualTo(Duration.ofSeconds(120));
    }

    @Test
    void shouldRejectDurationsOutsideConfiguredBounds() {
        QueryExecutionTimeoutProperties properties = new QueryExecutionTimeoutProperties();

        assertThatThrownBy(() -> properties.setMaxRequestDuration(Duration.ofMillis(999)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxRequestDuration(Duration.ofSeconds(121)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxRequestDuration(null))
                .isInstanceOf(NullPointerException.class);
    }
}
