package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * 依据调用方提供的完整版本身份，解析出可执行的 Query Definition。
 *
 * <p>DRAFT 版本永远不可执行。PUBLISHED、DEPRECATED 和 RETIRED 版本只能通过各自的精确
 * 版本键解析，这样既保留了既有的引用关系，也不会引入"最新版本"或生命周期回退。</p>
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
