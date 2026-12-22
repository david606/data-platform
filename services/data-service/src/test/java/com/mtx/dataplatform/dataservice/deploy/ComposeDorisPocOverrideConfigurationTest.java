package com.mtx.dataplatform.dataservice.deploy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class ComposeDorisPocOverrideConfigurationTest {

    private static final Path OVERRIDE = locateOverrideFile();

    @Test
    void dataServiceShouldExposeFiveStorageProfilesAndReasonableDorisTimeout() throws Exception {
        String content = Files.readString(OVERRIDE);

        assertThat(content).contains("PLATFORM_DORIS_DATASOURCE_CONNECTION_TIMEOUT: \"5000ms\"");
        Matcher jsonMatcher = Pattern.compile("SPRING_APPLICATION_JSON: '(\\{.*\\})'").matcher(content);
        assertThat(jsonMatcher.find()).isTrue();

        JsonNode profiles = new ObjectMapper().readTree(jsonMatcher.group(1))
                .path("platform").path("data-service").path("storage-profiles");
        assertThat(profiles.isArray()).isTrue();
        assertThat(profiles).hasSize(5);
        assertThat(profiles.findValuesAsText("storage-profile-id"))
                .containsExactly(
                        "local-worker-output-v1",
                        "doris-poc-events-v1",
                        "doris-ods-order-poc-v1",
                        "doris-ods-payment-poc-v1",
                        "doris-example-meituan-order-v1");
    }

    @Test
    void workerRunnerShouldRemainDisabled() throws Exception {
        String content = Files.readString(OVERRIDE);
        assertThat(content).contains("WORKER_RUNTIME_RUNNER_ENABLED: \"false\"");
    }

    @Test
    void defaultComposeShouldNotRequireAlienwareDoris() throws Exception {
        Path defaultCompose = OVERRIDE.getParent().resolve("compose.yaml");
        assertThat(defaultCompose).exists();
        String content = Files.readString(defaultCompose);
        assertThat(content).doesNotContain("192.168.0.198");
        assertThat(content).doesNotContain("doris-ods-order-poc-v1");
        assertThat(content).doesNotContain("doris-ods-payment-poc-v1");
        assertThat(content).doesNotContain("doris-example-meituan-order-v1");
    }

    private static Path locateOverrideFile() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve("deploy/compose/compose.doris-poc.override.yaml");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("compose.doris-poc.override.yaml not found from " + Path.of("").toAbsolutePath());
    }
}