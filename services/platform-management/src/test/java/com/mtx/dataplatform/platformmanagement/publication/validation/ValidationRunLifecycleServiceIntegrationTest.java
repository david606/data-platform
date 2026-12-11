package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Validation Run 执行生命周期真实 MySQL 集成测试。
 * 验证 RUNNING 创建、Intent 原子迁移、租约过期收敛及重复启动保护。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ValidationRunLifecycleServiceIntegrationTest {

    @Autowired
    private ValidationRunLifecycleService service;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ValidationRuleSetRegistryService ruleSetRegistry;

    private String writeIntentId;
    private String manifestId;

    @BeforeEach
    void createFixture() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        writeIntentId = "validation-intent-" + suffix;
        manifestId = "validation-manifest-" + suffix;

        ruleSetRegistry.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                "orders-quality",
                "v1",
                java.util.List.of(
                        new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "1", true),
                        new ValidationRuleSetRegistryService.RuleDefinition("row-count", "1", false)
                )
        ));

        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    accepted_event_id, worker_output_manifest_ref, worker_result_digest,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version,
                    expected_pointer_revision, expected_dataset_version_id,
                    selected_validation_run_id, status, state_revision,
                    created_at, updated_at, terminal_at
                ) VALUES (
                    ?, ?, ?, ?, 1,
                    ?, ?, UNHEX(?),
                    'validation-test', ?, UNHEX(?),
                    'orders-pipeline', 'v1', 'manifest://input', UNHEX(?),
                    'orders-contract', 'contract-v1', 'schema-v1',
                    0, NULL, NULL, 'OUTPUT_REGISTERED', 1,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), NULL
                )
                """,
                writeIntentId,
                "dataset-" + suffix,
                "task-" + suffix,
                "attempt-" + suffix,
                "event-" + suffix,
                "manifest://worker/" + suffix,
                "a".repeat(64),
                "key-" + suffix,
                "b".repeat(64),
                "c".repeat(64)
        );

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, member_count, registered_at
                ) VALUES (?, ?, ?, UNHEX(?), 'manifest-schema-v1', 1, UTC_TIMESTAMP(6))
                """,
                manifestId,
                writeIntentId,
                "manifest://worker/" + suffix,
                "d".repeat(64)
        );
    }

    @AfterEach
    void cleanFixture() {
        if (writeIntentId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_validation_rule_result
                WHERE validation_run_id IN (
                    SELECT validation_run_id FROM dataset_validation_run WHERE write_intent_id = ?
                )
                """, writeIntentId);
        jdbcTemplate.update("""
                DELETE FROM dataset_validation_run WHERE write_intent_id = ?
                """, writeIntentId);
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                """, writeIntentId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", writeIntentId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", writeIntentId);
    }

    @Test
    void shouldStartRunAndMoveIntentAtomicallyToValidating() {
        ValidationRunLifecycleService.ValidationRunStarted started = service.start(command());

        assertThat(started.validationRunId()).isNotBlank();
        assertThat(started.manifestId()).isEqualTo(manifestId);
        assertThat(started.executionToken()).hasSize(32);
        assertThat(jdbcTemplate.queryForMap("""
                SELECT run_status, result, execution_token, lease_expires_at, completed_at,
                       manifest_digest, contract_version, rule_set_id, rule_set_version
                FROM dataset_validation_run WHERE validation_run_id = ?
                """, started.validationRunId()))
                .containsEntry("run_status", "RUNNING")
                .containsEntry("result", null)
                .containsEntry("execution_token", started.executionToken())
                .containsEntry("contract_version", "contract-v1")
                .containsEntry("rule_set_id", "orders-quality")
                .containsEntry("rule_set_version", "v1");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("VALIDATING");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND from_state = 'OUTPUT_REGISTERED' AND to_state = 'VALIDATING'
                  AND reason_code = 'VALIDATION_RUN_STARTED'
                """, Integer.class, writeIntentId)).isEqualTo(1);

        assertThatThrownBy(() -> service.start(command()))
                .isInstanceOf(ValidationRunLifecycleService.WriteIntentStateConflictException.class);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_run WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isEqualTo(1);
    }

    @Test
    void shouldRenewLeaseOnlyWhileCurrentExecutionTokenIsUnexpired() {
        ValidationRunLifecycleService.ValidationRunStarted started = service.start(command());

        ValidationRunLifecycleService.ValidationRunLeaseRenewed renewed = service.renewLease(
                new ValidationRunLifecycleService.RenewValidationRunLeaseCommand(
                        started.validationRunId(), started.executionToken(), Duration.ofMinutes(3)
                )
        );

        assertThat(renewed.leaseExpiresAt()).isAfter(
                jdbcTemplate.queryForObject("""
                        SELECT started_at FROM dataset_validation_run WHERE validation_run_id = ?
                        """, java.time.LocalDateTime.class, started.validationRunId())
        );
        assertThatThrownBy(() -> service.renewLease(
                new ValidationRunLifecycleService.RenewValidationRunLeaseCommand(
                        started.validationRunId(), "stale-execution-token", Duration.ofMinutes(3)
                )
        )).isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);

        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE validation_run_id = ?
                """, started.validationRunId());
        assertThatThrownBy(() -> service.renewLease(
                new ValidationRunLifecycleService.RenewValidationRunLeaseCommand(
                        started.validationRunId(), started.executionToken(), Duration.ofMinutes(3)
                )
        )).isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);
        assertThat(service.recoverExpiredRuns(10, "validation-recovery")).isEqualTo(1);
    }

    @Test
    void shouldRecoverExpiredRunAsIndeterminateAndReturnIntentToOutputRegistered() {
        ValidationRunLifecycleService.ValidationRunStarted started = service.start(command());
        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE validation_run_id = ?
                """, started.validationRunId());

        assertThat(service.recoverExpiredRuns(10, "validation-recovery")).isEqualTo(1);

        assertThat(jdbcTemplate.queryForMap("""
                SELECT run_status, result, execution_token, lease_expires_at, completed_at
                FROM dataset_validation_run WHERE validation_run_id = ?
                """, started.validationRunId()))
                .containsEntry("run_status", "COMPLETED")
                .containsEntry("result", "INDETERMINATE")
                .containsEntry("execution_token", null)
                .containsEntry("lease_expires_at", null);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND from_state = 'VALIDATING' AND to_state = 'OUTPUT_REGISTERED'
                  AND reason_code = 'VALIDATION_LEASE_EXPIRED'
                """, Integer.class, writeIntentId)).isEqualTo(1);
        assertThat(service.recoverExpiredRuns(10, "validation-recovery")).isZero();

        // Recovery clears the execution token; a late heartbeat from the former runner cannot revive it.
        assertThatThrownBy(() -> service.renewLease(
                new ValidationRunLifecycleService.RenewValidationRunLeaseCommand(
                        started.validationRunId(), started.executionToken(), Duration.ofMinutes(3)
                )
        )).isInstanceOf(ValidationRunCompletionService.ValidationExecutionFencedException.class);
    }

    @Test
    void shouldAllowConcurrentRecoveryWorkersToRecoverAnExpiredRunOnlyOnce() throws Exception {
        ValidationRunLifecycleService.ValidationRunStarted started = service.start(command());
        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE validation_run_id = ?
                """, started.validationRunId());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = workers.submit(() -> {
                ready.countDown();
                if (!start.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Recovery workers were not released");
                }
                return service.recoverExpiredRuns(10, "recovery-worker-1");
            });
            Future<Integer> second = workers.submit(() -> {
                ready.countDown();
                if (!start.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Recovery workers were not released");
                }
                return service.recoverExpiredRuns(10, "recovery-worker-2");
            });

            assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int recoveredByFirst = first.get(5, TimeUnit.SECONDS);
            int recoveredBySecond = second.get(5, TimeUnit.SECONDS);

            assertThat(recoveredByFirst + recoveredBySecond).isEqualTo(1);
        } finally {
            start.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(jdbcTemplate.queryForMap("""
                SELECT run_status, result, execution_token, lease_expires_at
                FROM dataset_validation_run WHERE validation_run_id = ?
                """, started.validationRunId()))
                .containsEntry("run_status", "COMPLETED")
                .containsEntry("result", "INDETERMINATE")
                .containsEntry("execution_token", null)
                .containsEntry("lease_expires_at", null);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND reason_code = 'VALIDATION_LEASE_EXPIRED'
                """, Integer.class, writeIntentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
    }

    @Test
    void shouldFenceRenewalAndEventuallyRecoverWhenLeaseExpiresDuringConcurrentRace() throws Exception {
        ValidationRunLifecycleService.ValidationRunStarted started = service.start(command());
        jdbcTemplate.update("""
                UPDATE dataset_validation_run
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE validation_run_id = ?
                """, started.validationRunId());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        int recovered;
        boolean renewalSucceeded;
        try {
            Future<Boolean> renewal = workers.submit(() -> {
                ready.countDown();
                if (!start.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Lease race workers were not released");
                }
                try {
                    service.renewLease(new ValidationRunLifecycleService.RenewValidationRunLeaseCommand(
                            started.validationRunId(), started.executionToken(), Duration.ofMinutes(3)
                    ));
                    return true;
                } catch (ValidationRunCompletionService.ValidationExecutionFencedException expected) {
                    return false;
                }
            });
            Future<Integer> recovery = workers.submit(() -> {
                ready.countDown();
                if (!start.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Lease race workers were not released");
                }
                return service.recoverExpiredRuns(10, "lease-race-recovery");
            });

            assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            renewalSucceeded = renewal.get(5, TimeUnit.SECONDS);
            recovered = recovery.get(5, TimeUnit.SECONDS);
        } finally {
            start.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(3, TimeUnit.SECONDS)).isTrue();
        }

        // An already-expired lease can never be revived. SKIP LOCKED may defer recovery
        // when the renewal transaction briefly owns the Run row, so retry after both racers exit.
        assertThat(renewalSucceeded).isFalse();
        if (recovered == 0) {
            recovered = service.recoverExpiredRuns(10, "lease-race-recovery-retry");
        }
        assertThat(recovered).isEqualTo(1);
        assertThat(jdbcTemplate.queryForMap("""
                SELECT run_status, result, execution_token, lease_expires_at
                FROM dataset_validation_run WHERE validation_run_id = ?
                """, started.validationRunId()))
                .containsEntry("run_status", "COMPLETED")
                .containsEntry("result", "INDETERMINATE")
                .containsEntry("execution_token", null)
                .containsEntry("lease_expires_at", null);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND reason_code = 'VALIDATION_LEASE_EXPIRED'
                """, Integer.class, writeIntentId)).isEqualTo(1);
        assertThat(service.recoverExpiredRuns(10, "lease-race-recovery-final")).isZero();
    }

    @Test
    void shouldRejectStartingValidationWhenRuleSetVersionIsNotRegistered() {
        assertThatThrownBy(() -> service.start(new ValidationRunLifecycleService.StartValidationRunCommand(
                writeIntentId, "missing-quality-set", "v1", Duration.ofMinutes(2),
                "integration-test", writeIntentId
        ))).isInstanceOf(ValidationRunLifecycleService.RuleSetNotFoundException.class);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_run WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isZero();
    }

    @Test
    void shouldRejectStartingValidationWithoutRegisteredManifest() {
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", writeIntentId);

        assertThatThrownBy(() -> service.start(command()))
                .isInstanceOf(ValidationRunLifecycleService.ManifestNotFoundException.class);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_run WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isZero();
    }

    private ValidationRunLifecycleService.StartValidationRunCommand command() {
        return new ValidationRunLifecycleService.StartValidationRunCommand(
                writeIntentId,
                "orders-quality",
                "v1",
                Duration.ofMinutes(2),
                "integration-test",
                writeIntentId
        );
    }
}
