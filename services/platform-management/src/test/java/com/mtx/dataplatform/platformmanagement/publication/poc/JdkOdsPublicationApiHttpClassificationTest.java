package com.mtx.dataplatform.platformmanagement.publication.poc;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class JdkOdsPublicationApiHttpClassificationTest {

    @ParameterizedTest
    @MethodSource("transientStatuses")
    void shouldTreatListedStatusesAsTransient(int statusCode) {
        assertThat(JdkOdsPublicationApi.isTransientHttpStatus(statusCode)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("deterministicClientStatuses")
    void shouldTreatOtherClientErrorsAsDeterministic(int statusCode) {
        assertThat(JdkOdsPublicationApi.isTransientHttpStatus(statusCode)).isFalse();
    }

  private static Stream<Arguments> transientStatuses() {
        return Stream.of(429, 500, 502, 503, 504).map(Arguments::of);
    }

    private static Stream<Arguments> deterministicClientStatuses() {
        return Stream.of(400, 401, 403, 404, 409, 422).map(Arguments::of);
    }
}