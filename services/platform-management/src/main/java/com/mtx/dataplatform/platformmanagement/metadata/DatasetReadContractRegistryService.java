package com.mtx.dataplatform.platformmanagement.metadata;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.JcsCanonicalizer;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Metadata 模块的 Dataset Read Contract 唯一持久化入口。
 *
 * <p>语义正文按完整版本身份只登记一次；重复登记只有在 Digest Profile 和摘要完全一致时才幂等。
 * 生命周期状态单独存储并通过行锁前进，不能通过重新登记正文覆盖。历史解析使用完整身份，
 * 不提供 latest 或版本回退；新执行绑定必须使用 PUBLISHED 版本。</p>
 */
@Service
public class DatasetReadContractRegistryService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    // Platform Management does not expose a shared ObjectMapper bean; keep the registry codec local
    // so its canonical persistence format cannot be changed by unrelated application-wide Jackson settings.
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final DatasetReadContractDigestCalculator digestCalculator =
            new DatasetReadContractDigestCalculator();

    public DatasetReadContractRegistryService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public RegistrationResult registerDraft(DatasetReadContract contract) {
        validateIdentity(contract);
        if (contract.status() != DatasetReadContract.Status.DRAFT) {
            throw new IllegalArgumentException("Only DRAFT contracts can be registered");
        }
        String calculatedDigest = digestCalculator.calculate(contract);
        if (!calculatedDigest.equals(contract.identity().contractDigest())) {
            throw new ContractDigestMismatchException(contract.identity());
        }
        String canonicalContent = canonicalContent(contract);

        try {
            RegistrationResult result = transactionTemplate.execute(status -> {
                DatasetReadContractIdentity identity = contract.identity();
                jdbcTemplate.update("""
                        INSERT IGNORE INTO dataset_read_contract (dataset_id, contract_id, created_at)
                        VALUES (?, ?, UTC_TIMESTAMP(6))
                        """, identity.datasetId(), identity.contractId());

                StoredVersion existing = findStored(identity, true);
                if (existing != null) {
                    verifySameVersion(identity, existing, contract.digestProfile(), calculatedDigest);
                    return new RegistrationResult(identity, existing.status(), false);
                }

                jdbcTemplate.update("""
                        INSERT INTO dataset_read_contract_version (
                            dataset_id, contract_id, contract_version, schema_version,
                            digest_profile, contract_digest, canonical_content, status,
                            state_revision, registered_at, updated_at
                        ) VALUES (?, ?, ?, ?, ?, UNHEX(?), ?, 'DRAFT', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                        """,
                        identity.datasetId(), identity.contractId(), identity.contractVersion(),
                        identity.schemaVersion(), contract.digestProfile(), calculatedDigest, canonicalContent
                );
                return new RegistrationResult(identity, DatasetReadContract.Status.DRAFT, true);
            });
            return Objects.requireNonNull(result, "Contract registration transaction returned no result");
        } catch (DuplicateKeyException duplicate) {
            StoredVersion stored = findStored(contract.identity(), false);
            if (stored == null) {
                throw duplicate;
            }
            verifySameVersion(contract.identity(), stored, contract.digestProfile(), calculatedDigest);
            return new RegistrationResult(contract.identity(), stored.status(), false);
        }
    }

    /** Resolve an immutable historical definition by its complete identity, regardless of lifecycle status. */
    public DatasetReadContract resolveExact(DatasetReadContractIdentity identity) {
        validateIdentity(identity);
        StoredVersion stored = findStored(identity, false);
        if (stored == null) {
            throw new ContractVersionNotFoundException(identity);
        }
        verifyDigest(identity, stored.contractDigest());
        return decodeAndVerify(identity, stored);
    }

    /** Resolve a contract for a new execution/query binding; deprecated versions remain available for history only. */
    public DatasetReadContract resolveForBinding(DatasetReadContractIdentity identity) {
        DatasetReadContract contract = resolveExact(identity);
        if (contract.status() != DatasetReadContract.Status.PUBLISHED) {
            throw new ContractNotAvailableForBindingException(identity, contract.status());
        }
        return contract;
    }

    public DatasetReadContract publish(DatasetReadContractIdentity identity) {
        return transition(identity, DatasetReadContract.Status.DRAFT, DatasetReadContract.Status.PUBLISHED);
    }

    public DatasetReadContract deprecate(DatasetReadContractIdentity identity) {
        return transition(identity, DatasetReadContract.Status.PUBLISHED, DatasetReadContract.Status.DEPRECATED);
    }

    public DatasetReadContract retire(DatasetReadContractIdentity identity) {
        return transition(identity, DatasetReadContract.Status.DEPRECATED, DatasetReadContract.Status.RETIRED);
    }

    private DatasetReadContract transition(
            DatasetReadContractIdentity identity,
            DatasetReadContract.Status expected,
            DatasetReadContract.Status target
    ) {
        validateIdentity(identity);
        transactionTemplate.executeWithoutResult(status -> {
            StoredVersion stored = findStored(identity, true);
            if (stored == null) {
                throw new ContractVersionNotFoundException(identity);
            }
            verifyDigest(identity, stored.contractDigest());
            if (stored.status() == target) {
                return;
            }
            if (stored.status() != expected) {
                throw new InvalidContractLifecycleTransitionException(identity, stored.status(), target);
            }
            int updated = jdbcTemplate.update("""
                    UPDATE dataset_read_contract_version
                    SET status = ?, state_revision = state_revision + 1,
                        updated_at = UTC_TIMESTAMP(6),
                        published_at = CASE WHEN ? = 'PUBLISHED' THEN UTC_TIMESTAMP(6) ELSE published_at END,
                        deprecated_at = CASE WHEN ? = 'DEPRECATED' THEN UTC_TIMESTAMP(6) ELSE deprecated_at END,
                        retired_at = CASE WHEN ? = 'RETIRED' THEN UTC_TIMESTAMP(6) ELSE retired_at END
                    WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                      AND status = ? AND state_revision = ? AND contract_digest = UNHEX(?)
                    """,
                    target.name(), target.name(), target.name(), target.name(),
                    identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion(),
                    expected.name(), stored.stateRevision(), identity.contractDigest()
            );
            if (updated != 1) {
                throw new IllegalStateException("Contract lifecycle transition lost its locked version row");
            }
        });
        return resolveExact(identity);
    }

    private DatasetReadContract decodeAndVerify(DatasetReadContractIdentity requested, StoredVersion stored) {
        try {
            String canonical = JcsCanonicalizer.canonicalize(stored.canonicalContent());
            if (!canonical.equals(stored.canonicalContent())) {
                throw new ContractRegistryIntegrityException("Stored Contract content is not canonical JCS");
            }
            DatasetReadContract persisted = objectMapper.readValue(canonical, DatasetReadContract.class);
            DatasetReadContractIdentity actual = persisted.identity();
            if (!actual.datasetId().equals(requested.datasetId())
                    || !actual.contractId().equals(requested.contractId())
                    || !actual.contractVersion().equals(requested.contractVersion())
                    || !actual.schemaVersion().equals(requested.schemaVersion())
                    || !actual.contractDigest().equals(HexFormat.of().formatHex(stored.contractDigest()))) {
                throw new ContractRegistryIntegrityException("Stored Contract identity does not match its registry key");
            }
            if (!stored.digestProfile().equals(persisted.digestProfile())
                    || !digestCalculator.calculate(persisted).equals(HexFormat.of().formatHex(stored.contractDigest()))) {
                throw new ContractRegistryIntegrityException("Stored Contract semantic digest verification failed");
            }
            return new DatasetReadContract(
                    new DatasetReadContractIdentity(
                            actual.datasetId(), actual.contractId(), actual.contractVersion(),
                            actual.schemaVersion(), HexFormat.of().formatHex(stored.contractDigest())
                    ),
                    stored.status(), persisted.digestProfile(), persisted.logicalObjects(),
                    persisted.queryCapabilities(), persisted.compatibility()
            );
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new ContractRegistryIntegrityException(
                    "Unable to decode or verify stored Contract content", exception
            );
        }
    }

    private String canonicalContent(DatasetReadContract contract) {
        try {
            return JcsCanonicalizer.canonicalize(objectMapper.writeValueAsString(contract));
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new IllegalArgumentException("Unable to encode Dataset Read Contract as canonical JSON", exception);
        }
    }

    private StoredVersion findStored(DatasetReadContractIdentity identity, boolean lock) {
        String sql = """
                SELECT digest_profile, contract_digest, canonical_content, status, state_revision
                FROM dataset_read_contract_version
                WHERE dataset_id = ? AND contract_id = ? AND contract_version = ? AND schema_version = ?
                """ + (lock ? " FOR UPDATE" : "");
        List<StoredVersion> rows = jdbcTemplate.query(sql,
                (rs, rowNum) -> new StoredVersion(
                        rs.getString("digest_profile"),
                        rs.getBytes("contract_digest"),
                        rs.getString("canonical_content"),
                        DatasetReadContract.Status.valueOf(rs.getString("status")),
                        rs.getLong("state_revision")
                ),
                identity.datasetId(), identity.contractId(), identity.contractVersion(), identity.schemaVersion()
        );
        return rows.stream().findFirst().orElse(null);
    }

    private static void verifySameVersion(
            DatasetReadContractIdentity identity,
            StoredVersion stored,
            String digestProfile,
            String digest
    ) {
        if (!stored.digestProfile().equals(digestProfile)
                || !MessageDigest.isEqual(stored.contractDigest(), HexFormat.of().parseHex(digest))) {
            throw new ContractVersionConflictException(identity);
        }
    }

    private static void verifyDigest(DatasetReadContractIdentity identity, byte[] storedDigest) {
        if (!MessageDigest.isEqual(storedDigest, HexFormat.of().parseHex(identity.contractDigest()))) {
            throw new ContractDigestMismatchException(identity);
        }
    }

    private static void validateIdentity(DatasetReadContract contract) {
        Objects.requireNonNull(contract, "contract");
        validateIdentity(contract.identity());
    }

    private static void validateIdentity(DatasetReadContractIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        if (identity.datasetId().length() > 64 || identity.contractId().length() > 64
                || identity.contractVersion().length() > 128 || identity.schemaVersion().length() > 128) {
            throw new IllegalArgumentException("Dataset Read Contract identity exceeds registry storage limits");
        }
    }

    private record StoredVersion(
            String digestProfile,
            byte[] contractDigest,
            String canonicalContent,
            DatasetReadContract.Status status,
            long stateRevision
    ) { }

    public record RegistrationResult(
            DatasetReadContractIdentity identity,
            DatasetReadContract.Status status,
            boolean created
    ) { }

    public static class ContractVersionNotFoundException extends RuntimeException {
        public ContractVersionNotFoundException(DatasetReadContractIdentity identity) {
            super("Dataset Read Contract version was not found: " + identity.contractId() + "/" + identity.contractVersion());
        }
    }

    public static class ContractDigestMismatchException extends RuntimeException {
        public ContractDigestMismatchException(DatasetReadContractIdentity identity) {
            super("Dataset Read Contract digest does not match the registered version: " + identity.contractId());
        }
    }

    public static class ContractVersionConflictException extends RuntimeException {
        public ContractVersionConflictException(DatasetReadContractIdentity identity) {
            super("Dataset Read Contract version is already registered with different content: "
                    + identity.contractId() + "/" + identity.contractVersion());
        }
    }

    public static class ContractNotAvailableForBindingException extends RuntimeException {
        public ContractNotAvailableForBindingException(
                DatasetReadContractIdentity identity, DatasetReadContract.Status status
        ) {
            super("Dataset Read Contract is not available for new binding: " + identity.contractId() + " (" + status + ")");
        }
    }

    public static class InvalidContractLifecycleTransitionException extends RuntimeException {
        public InvalidContractLifecycleTransitionException(
                DatasetReadContractIdentity identity,
                DatasetReadContract.Status current,
                DatasetReadContract.Status target
        ) {
            super("Invalid Dataset Read Contract lifecycle transition for " + identity.contractId()
                    + ": " + current + " -> " + target);
        }
    }

    public static class ContractRegistryIntegrityException extends RuntimeException {
        public ContractRegistryIntegrityException(String message) {
            super(message);
        }
        public ContractRegistryIntegrityException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
