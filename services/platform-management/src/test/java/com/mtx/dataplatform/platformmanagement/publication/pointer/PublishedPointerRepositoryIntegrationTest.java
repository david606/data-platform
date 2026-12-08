package com.mtx.dataplatform.platformmanagement.publication.pointer;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class PublishedPointerRepositoryIntegrationTest {

    @Autowired
    private PublishedPointerRepository repository;

    @Test
    void shouldReturnEmptyWhenPointerDoesNotExist() {
        var result = repository.findByDatasetId(
                "test-dataset-pointer-not-exist"
        );

        assertThat(result).isEmpty();
    }

    @Test
    void shouldRejectBlankDatasetId() {
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> repository.findByDatasetId(" ")
        );
    }
}