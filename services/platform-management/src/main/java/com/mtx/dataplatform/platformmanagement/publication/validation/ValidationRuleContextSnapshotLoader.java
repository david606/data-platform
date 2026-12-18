package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 从 Publication Control 的单一 MySQL 一致性快照构造可信规则上下文。
 *
 * <p>调用者只能提供 Run ID 和执行令牌；所有业务身份、版本和 Manifest 成员均从数据库读取。
 * 读取事务只覆盖快照装载，规则执行必须在事务结束后进行。</p>
 */
@Service
public class ValidationRuleContextSnapshotLoader {

    private final JdbcTemplate jdbcTemplate;
    private final ValidationRuleSetRegistryService ruleSets;
    private final TransactionTemplate readTransaction;

    public ValidationRuleContextSnapshotLoader(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ValidationRuleSetRegistryService ruleSets
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.ruleSets = ruleSets;
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
        this.readTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public ValidationRuleContext load(String validationRunId, String executionToken) {
        return loadSnapshot(validationRunId, executionToken).context();
    }

    public LoadedSnapshot loadSnapshot(String validationRunId, String executionToken) {
        requireText(validationRunId, "validationRunId");
        requireText(executionToken, "executionToken");
        LoadedSnapshot snapshot = readTransaction.execute(status -> loadInSnapshot(validationRunId, executionToken));
        return Objects.requireNonNull(snapshot, "Validation context snapshot transaction returned no result");
    }

    private LoadedSnapshot loadInSnapshot(String validationRunId, String executionToken) {
        RunSnapshot run = jdbcTemplate.query("""
                SELECT validation_run_id, write_intent_id, manifest_id, manifest_digest,
                       contract_version, rule_set_id, rule_set_version
                FROM dataset_validation_run
                WHERE validation_run_id = ?
                  AND run_status = 'RUNNING'
                  AND execution_token = ?
                  AND lease_expires_at > UTC_TIMESTAMP(6)
                """,
                (rs, rowNum) -> new RunSnapshot(
                        rs.getString("validation_run_id"),
                        rs.getString("write_intent_id"),
                        rs.getString("manifest_id"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("contract_version"),
                        rs.getString("rule_set_id"),
                        rs.getString("rule_set_version")
                ),
                validationRunId, executionToken
        ).stream().findFirst().orElseThrow(
                () -> new ValidationRunCompletionService.ValidationExecutionFencedException(validationRunId)
        );

        IntentSnapshot intent = jdbcTemplate.query("""
                SELECT write_intent_id, status, contract_version, dataset_id, task_id, attempt_id, fencing_token
                FROM dataset_write_intent
                WHERE write_intent_id = ?
                """,
                (rs, rowNum) -> new IntentSnapshot(
                        rs.getString("write_intent_id"),
                        rs.getString("status"),
                        rs.getString("contract_version"),
                        rs.getString("dataset_id"),
                        rs.getString("task_id"),
                        rs.getString("attempt_id"),
                        rs.getLong("fencing_token")
                ),
                run.writeIntentId()
        ).stream().findFirst().orElseThrow(
                () -> new ValidationRunCompletionService.ValidationSnapshotMismatchException(
                        "Validation Run references a missing Write Intent")
        );
        if (!"VALIDATING".equals(intent.status())) {
            throw new ValidationRunCompletionService.ValidationIntentStateConflictException(
                    intent.writeIntentId(), intent.status());
        }
        if (!Objects.equals(intent.contractVersion(), run.contractVersion())) {
            throw new ValidationRunCompletionService.ValidationSnapshotMismatchException(
                    "Contract Version does not match the Validation Run snapshot");
        }

        ManifestSnapshot manifest = jdbcTemplate.query("""
                SELECT manifest_id, manifest_ref, manifest_digest, manifest_schema_version, claim_generation, member_count
                FROM dataset_output_manifest
                WHERE write_intent_id = ?
                """,
                (rs, rowNum) -> new ManifestSnapshot(
                        rs.getString("manifest_id"),
                        rs.getString("manifest_ref"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("manifest_schema_version"),
                        rs.getObject("claim_generation") == null ? null : rs.getLong("claim_generation"),
                        rs.getInt("member_count")
                ),
                run.writeIntentId()
        ).stream().findFirst().orElseThrow(
                () -> new ValidationRunCompletionService.ValidationSnapshotMismatchException(
                        "Registered Manifest is missing")
        );
        if (!manifest.manifestId().equals(run.manifestId())
                || !MessageDigest.isEqual(manifest.manifestDigest(), run.manifestDigest())) {
            throw new ValidationRunCompletionService.ValidationSnapshotMismatchException(
                    "Manifest identity or digest does not match the Validation Run snapshot");
        }

        List<ValidationRuleContext.ManifestMember> members = jdbcTemplate.query("""
                SELECT object_key, logical_object_id, object_kind, physical_locator,
                       physical_object_version, schema_digest, content_digest, row_count, byte_size,
                       storage_engine, storage_profile_id
                FROM dataset_manifest_object
                WHERE manifest_id = ?
                ORDER BY object_key
                """,
                (rs, rowNum) -> new ValidationRuleContext.ManifestMember(
                        rs.getString("object_key"),
                        rs.getString("logical_object_id"),
                        rs.getString("object_kind"),
                        rs.getString("physical_locator"),
                        rs.getString("physical_object_version"),
                        HexFormat.of().formatHex(rs.getBytes("schema_digest")),
                        rs.getBytes("content_digest") == null
                                ? null : HexFormat.of().formatHex(rs.getBytes("content_digest")),
                        rs.getObject("row_count") == null ? null : rs.getLong("row_count"),
                        rs.getObject("byte_size") == null ? null : rs.getLong("byte_size"),
                        rs.getString("storage_engine"),
                        rs.getString("storage_profile_id")
                ),
                manifest.manifestId()
        );
        if (members.size() != manifest.memberCount() || members.isEmpty()) {
            throw new ValidationRunCompletionService.ValidationSnapshotMismatchException(
                    "Manifest member count does not match its registered snapshot");
        }

        List<ValidationRuleSetRegistryService.RuleDefinition> definitions =
                ruleSets.findRules(run.ruleSetId(), run.ruleSetVersion());
        Integer registeredRuleCount = jdbcTemplate.query("""
                SELECT rule_count FROM dataset_validation_rule_set
                WHERE rule_set_id = ? AND rule_set_version = ?
                """,
                rs -> rs.next() ? rs.getInt(1) : null,
                run.ruleSetId(), run.ruleSetVersion()
        );
        if (registeredRuleCount == null || registeredRuleCount < 1
                || definitions.size() != registeredRuleCount) {
            throw new ValidationRunCompletionService.ValidationRuleSetMissingException(
                    run.ruleSetId(), run.ruleSetVersion());
        }

        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("datasetId", intent.datasetId());
        attributes.put("taskId", intent.taskId());
        attributes.put("attemptId", intent.attemptId());
        attributes.put("fencingToken", Long.toString(intent.fencingToken()));
        attributes.put("manifestRef", manifest.manifestRef());
        attributes.put("manifestSchemaVersion", manifest.manifestSchemaVersion());
        if (manifest.claimGeneration() != null) {
            attributes.put("claimGeneration", Long.toString(manifest.claimGeneration()));
        }
        attributes.put("manifestMemberCount", Integer.toString(manifest.memberCount()));
        ValidationRuleContext context = new ValidationRuleContext(
                run.validationRunId(), run.writeIntentId(), run.contractVersion(),
                run.manifestId(), HexFormat.of().formatHex(run.manifestDigest()),
                run.ruleSetId(), run.ruleSetVersion(), members, attributes
        );
        return new LoadedSnapshot(context, definitions);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    public record LoadedSnapshot(
            ValidationRuleContext context,
            List<ValidationRuleSetRegistryService.RuleDefinition> ruleDefinitions
    ) {
        public LoadedSnapshot {
            Objects.requireNonNull(context, "context");
            ruleDefinitions = List.copyOf(Objects.requireNonNull(ruleDefinitions, "ruleDefinitions"));
        }
    }

    private record RunSnapshot(
            String validationRunId, String writeIntentId, String manifestId, byte[] manifestDigest,
            String contractVersion, String ruleSetId, String ruleSetVersion
    ) { }

    private record IntentSnapshot(
            String writeIntentId, String status, String contractVersion, String datasetId,
            String taskId, String attemptId, long fencingToken
    ) { }

    private record ManifestSnapshot(
            String manifestId, String manifestRef, byte[] manifestDigest,
            String manifestSchemaVersion, Long claimGeneration, int memberCount
    ) { }
}
