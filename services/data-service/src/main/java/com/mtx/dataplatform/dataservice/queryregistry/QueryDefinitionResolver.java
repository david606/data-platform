package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * Resolves an executable Query Definition by its complete, caller-supplied version identity.
 *
 * <p>DRAFT versions are never executable. PUBLISHED, DEPRECATED and RETIRED versions remain
 * resolvable only by their exact version key, which preserves already-established references
 * without introducing a latest-version or lifecycle fallback.</p>
 */
@Service
public final class QueryDefinitionResolver {

    private final QueryDefinitionRegistryRepository repository;
    private final QueryDefinitionCodec codec;

    public QueryDefinitionResolver(
            QueryDefinitionRegistryRepository repository,
            QueryDefinitionCodec codec
    ) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    public QueryDefinition resolveExact(
            String datasetId,
            String queryId,
            String queryVersion,
            QueryExecutionDeadline deadline
    ) {
        QueryDefinitionRegistryRepository.StoredQueryDefinition stored = repository
                .findExact(datasetId, queryId, queryVersion, deadline)
                .orElseThrow(() -> new QueryDefinitionNotFoundException(datasetId, queryId, queryVersion));

        if (stored.status() == QueryDefinitionRegistryRepository.LifecycleStatus.DRAFT) {
            throw new QueryDefinitionNotExecutableException(datasetId, queryId, queryVersion, stored.status());
        }
        return codec.decode(stored);
    }

    public static class QueryDefinitionNotFoundException extends RuntimeException {
        public QueryDefinitionNotFoundException(String datasetId, String queryId, String queryVersion) {
            super("Query Definition version not found: " + datasetId + "/" + queryId + "/" + queryVersion);
        }
    }

    public static class QueryDefinitionNotExecutableException extends RuntimeException {
        private final QueryDefinitionRegistryRepository.LifecycleStatus status;

        public QueryDefinitionNotExecutableException(
                String datasetId,
                String queryId,
                String queryVersion,
                QueryDefinitionRegistryRepository.LifecycleStatus status
        ) {
            super("Query Definition version is not executable: "
                    + datasetId + "/" + queryId + "/" + queryVersion + " (" + status + ")");
            this.status = Objects.requireNonNull(status, "status");
        }

        public QueryDefinitionRegistryRepository.LifecycleStatus status() {
            return status;
        }
    }
}
