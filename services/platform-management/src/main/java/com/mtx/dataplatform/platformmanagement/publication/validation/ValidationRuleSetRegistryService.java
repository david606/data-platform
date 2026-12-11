package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * <pre>
 * Validation Rule Set 不可变版本登记服务。
 * 用途：将规则身份、版本和必需属性固化为可审计快照，避免结果提交者自行定义“哪些规则算必需”。
 * 同一 Rule Set ID/Version 只允许登记一次；相同定义幂等返回，不同定义拒绝覆盖。
 * </pre>
 */
@Service
public class ValidationRuleSetRegistryService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public ValidationRuleSetRegistryService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public RegisteredRuleSet register(RegisterRuleSetCommand command) {
        validate(command);
        List<RuleDefinition> rules = command.rules().stream()
                .sorted(Comparator.comparing(RuleDefinition::ruleId))
                .toList();
        byte[] digest = digest(rules);

        RegisteredRuleSet result = transactionTemplate.execute(status -> {
            List<StoredRuleSet> existing = jdbcTemplate.query("""
                    SELECT definition_digest, rule_count
                    FROM dataset_validation_rule_set
                    WHERE rule_set_id = ? AND rule_set_version = ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> new StoredRuleSet(
                            rs.getBytes("definition_digest"),
                            rs.getInt("rule_count")
                    ),
                    command.ruleSetId(),
                    command.ruleSetVersion()
            );
            if (!existing.isEmpty()) {
                StoredRuleSet stored = existing.getFirst();
                if (stored.ruleCount() != rules.size()
                        || !MessageDigest.isEqual(stored.definitionDigest(), digest)) {
                    throw new RuleSetVersionConflictException(command.ruleSetId(), command.ruleSetVersion());
                }
                return new RegisteredRuleSet(command.ruleSetId(), command.ruleSetVersion(),
                        HexFormat.of().formatHex(digest), rules.size(), false);
            }

            jdbcTemplate.update("""
                    INSERT INTO dataset_validation_rule_set (
                        rule_set_id, rule_set_version, definition_digest, rule_count, registered_at
                    ) VALUES (?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """,
                    command.ruleSetId(), command.ruleSetVersion(), digest, rules.size()
            );
            for (RuleDefinition rule : rules) {
                jdbcTemplate.update("""
                        INSERT INTO dataset_validation_rule_set_rule (
                            rule_set_id, rule_set_version, rule_id, rule_version, required
                        ) VALUES (?, ?, ?, ?, ?)
                        """,
                        command.ruleSetId(), command.ruleSetVersion(),
                        rule.ruleId(), rule.ruleVersion(), rule.required()
                );
            }
            return new RegisteredRuleSet(command.ruleSetId(), command.ruleSetVersion(),
                    HexFormat.of().formatHex(digest), rules.size(), true);
        });
        return Objects.requireNonNull(result, "Rule Set registration transaction returned no result");
    }

    public List<RuleDefinition> findRules(String ruleSetId, String ruleSetVersion) {
        requireText(ruleSetId, "ruleSetId");
        requireText(ruleSetVersion, "ruleSetVersion");
        return jdbcTemplate.query("""
                SELECT rule_id, rule_version, required
                FROM dataset_validation_rule_set_rule
                WHERE rule_set_id = ? AND rule_set_version = ?
                ORDER BY rule_id
                """,
                (rs, rowNum) -> new RuleDefinition(
                        rs.getString("rule_id"),
                        rs.getString("rule_version"),
                        rs.getBoolean("required")
                ),
                ruleSetId, ruleSetVersion
        );
    }

    private static void validate(RegisterRuleSetCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.ruleSetId(), "ruleSetId");
        requireText(command.ruleSetVersion(), "ruleSetVersion");
        if (command.ruleSetId().length() > 64 || command.ruleSetVersion().length() > 128) {
            throw new IllegalArgumentException("Rule Set identity exceeds storage limits");
        }
        if (command.rules() == null || command.rules().isEmpty()) {
            throw new IllegalArgumentException("A Rule Set must contain at least one rule");
        }
        Set<String> ids = new HashSet<>();
        for (RuleDefinition rule : command.rules()) {
            Objects.requireNonNull(rule, "rule");
            requireText(rule.ruleId(), "ruleId");
            requireText(rule.ruleVersion(), "ruleVersion");
            if (rule.ruleId().length() > 128 || rule.ruleVersion().length() > 128) {
                throw new IllegalArgumentException("Rule identity exceeds storage limits");
            }
            if (!ids.add(rule.ruleId())) {
                throw new IllegalArgumentException("Duplicate ruleId in Rule Set: " + rule.ruleId());
            }
        }
    }

    private static byte[] digest(List<RuleDefinition> rules) {
        StringBuilder canonical = new StringBuilder("validation-rule-set-v1\n");
        for (RuleDefinition rule : rules) {
            canonical.append(rule.ruleId()).append('\t')
                    .append(rule.ruleVersion()).append('\t')
                    .append(rule.required() ? "1" : "0").append('\n');
        }
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    public record RuleDefinition(String ruleId, String ruleVersion, boolean required) { }
    public record RegisterRuleSetCommand(String ruleSetId, String ruleSetVersion, List<RuleDefinition> rules) { }
    public record RegisteredRuleSet(
            String ruleSetId, String ruleSetVersion, String definitionDigest, int ruleCount, boolean created
    ) { }
    private record StoredRuleSet(byte[] definitionDigest, int ruleCount) { }

    public static class RuleSetVersionConflictException extends RuntimeException {
        public RuleSetVersionConflictException(String id, String version) {
            super("Validation Rule Set version is already registered with a different definition: " + id + "/" + version);
        }
    }
}
