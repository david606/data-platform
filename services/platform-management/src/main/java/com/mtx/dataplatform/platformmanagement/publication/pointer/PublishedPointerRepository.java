package com.mtx.dataplatform.platformmanagement.publication.pointer;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

@Repository
public class PublishedPointerRepository {

    private static final String FIND_BY_DATASET_ID_SQL = """
            SELECT
                dataset_id,
                current_dataset_version_id,
                current_publication_id,
                pointer_revision,
                updated_at
            FROM dataset_published_pointer
            WHERE dataset_id = ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public PublishedPointerRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<PublishedPointer> findByDatasetId(String datasetId) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }

        List<PublishedPointer> results = jdbcTemplate.query(
                FIND_BY_DATASET_ID_SQL,
                (rs, rowNum) -> {
                    Timestamp updatedAt = rs.getTimestamp("updated_at");

                    return new PublishedPointer(
                            rs.getString("dataset_id"),
                            rs.getString("current_dataset_version_id"),
                            rs.getString("current_publication_id"),
                            rs.getLong("pointer_revision"),
                            updatedAt.toLocalDateTime()
                    );
                },
                datasetId
        );

        return results.stream().findFirst();
    }
}