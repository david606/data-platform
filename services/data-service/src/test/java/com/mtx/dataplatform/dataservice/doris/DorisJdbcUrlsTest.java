package com.mtx.dataplatform.dataservice.doris;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DorisJdbcUrlsTest {

    @Test
    void acceptsOnlyThePocDatabaseWithoutCredentialsInTheUrl() {
        assertThat(DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://192.168.0.198:9030/data_platform_poc")).isEqualTo("data_platform_poc");
    }

    @Test
    void rejectsAnotherDatabase() {
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://192.168.0.198:9030/other_database"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("data_platform_poc");
    }

    @Test
    void rejectsCredentialsEmbeddedInTheUrl() {
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://root:secret@192.168.0.198:9030/data_platform_poc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能包含用户名或密码");
    }

    @Test
    void rejectsNonMysqlProtocolAndMissingDatabase() {
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:doris://192.168.0.198:9030/data_platform_poc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DorisJdbcUrls.requirePocDatabase(
                "jdbc:mysql://192.168.0.198:9030"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
