package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderReadModel;
import com.mtx.dataplatform.platformmanagement.publication.manifest.ManifestRegistrationService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver;
import com.mtx.dataplatform.platformmanagement.publication.validation.PocValidationRuleSetConfiguration;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunExecutionCoordinator;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 美团 DWD 转换成功后补齐既有 WriteIntent → Validation → Publication 链路。
 * 不写 Doris，复用 Worker 已产出的 Manifest 与物理行。
 */
@Service
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true")
@ConditionalOnBean({ManifestRegistrationService.class, ValidationRunExecutionCoordinator.class})
public class MeituanDwdPublicationService {

    static final String ACTOR = "meituan-dwd-auto";
    static final String CALLER_SCOPE = "meituan-dwd-auto";
    static final String TASK_TYPE = "MEITUAN_ORDER_DWD_TRANSFORM";

    private final WriteIntentService writeIntentService;
    private final ManifestRegistrationService manifestRegistrationService;
    private final OutputManifestResolver manifestResolver;
    private final ValidationRunExecutionCoordinator validationCoordinator;
    private final DatasetPublicationPreparationService preparationService;
    private final DatasetPublicationService publicationService;
    private final TaskControlAcceptedExecutionResultClient taskControlClient;
    private final JdbcTemplate jdbcTemplate;

    public MeituanDwdPublicationService(
            WriteIntentService writeIntentService,
            ManifestRegistrationService manifestRegistrationService,
            OutputManifestResolver manifestResolver,
            ValidationRunExecutionCoordinator validationCoordinator,
            DatasetPublicationPreparationService preparationService,
            DatasetPublicationService publicationService,
            TaskControlAcceptedExecutionResultClient taskControlClient,
            JdbcTemplate jdbcTemplate) {
        this.writeIntentService = writeIntentService;
        this.manifestRegistrationService = manifestRegistrationService;
        this.manifestResolver = manifestResolver;
        this.validationCoordinator = validationCoordinator;
        this.preparationService = preparationService;
        this.publicationService = publicationService;
        this.taskControlClient = taskControlClient;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Result publishSucceededTransform(Command command) {
        validate(command);
        AcceptedExecutionResult accepted = taskControlClient.findAccepted(
                command.taskId(), command.attemptId(), command.fencingToken(), command.eventId())
                .orElseThrow(() -> new WriteIntentService.AcceptedExecutionResultNotFoundException(command.eventId()));
        if (!"SUCCEEDED".equals(accepted.outcome())) {
            throw new IllegalStateException("MEITUAN_DWD_ACCEPTED_RESULT_NOT_SUCCEEDED");
        }
        if (accepted.outputManifestRef() == null || accepted.outputManifestRef().isBlank()) {
            throw new IllegalStateException("MEITUAN_DWD_OUTPUT_MANIFEST_MISSING");
        }

        WriteIntentService.WriteIntentResult intent = writeIntentService.findByExecution(
                DwdMeituanOrderReadModel.DATASET_ID, command.taskId(), command.attemptId())
                .orElseGet(() -> createIntent(command));
        return advance(intent, accepted.outputManifestRef(), command.taskId());
    }

    private WriteIntentService.WriteIntentResult createIntent(Command command) {
        String digest = DwdMeituanOrderReadModel.datasetReadContract().identity().contractDigest();
        return writeIntentService.create(new WriteIntentService.CreateWriteIntentCommand(
                DwdMeituanOrderReadModel.DATASET_ID,
                command.taskId(),
                command.attemptId(),
                command.fencingToken(),
                command.eventId(),
                CALLER_SCOPE,
                idempotencyKey(command.taskId(), command.attemptId()),
                command.pipelineId(),
                command.pipelineVersion(),
                command.inputManifestRef(),
                command.inputManifestDigest().toLowerCase(Locale.ROOT),
                DwdMeituanOrderReadModel.CONTRACT_ID,
                DwdMeituanOrderReadModel.CONTRACT_VERSION,
                DwdMeituanOrderReadModel.SCHEMA_VERSION,
                digest,
                ACTOR));
    }

    private Result advance(
            WriteIntentService.WriteIntentResult intent,
            String manifestRef,
            String taskId) {
        String status = currentStatus(intent.writeIntentId());
        if ("PUBLISHED".equals(status)) {
            return publishedResult(intent.writeIntentId());
        }
        if ("OPEN".equals(status)) {
            byte[] content = manifestResolver.resolve(manifestRef).content();
            manifestRegistrationService.register(new ManifestRegistrationService.RegisterManifestCommand(
                    intent.writeIntentId(),
                    manifestRef,
                    HexFormat.of().formatHex(sha256(content)),
                    ACTOR));
            status = currentStatus(intent.writeIntentId());
        }
        if ("OUTPUT_REGISTERED".equals(status)) {
            var validation = validationCoordinator.execute(
                    new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                            intent.writeIntentId(),
                            PocValidationRuleSetConfiguration.RULE_SET_ID,
                            PocValidationRuleSetConfiguration.RULE_SET_VERSION,
                            Duration.ofSeconds(30),
                            ACTOR,
                            taskId));
            if (!"PASSED".equals(validation.completed().result())) {
                throw new IllegalStateException("MEITUAN_DWD_VALIDATION_NOT_PASSED:"
                        + validation.completed().result());
            }
            status = currentStatus(intent.writeIntentId());
        }
        if ("READY_TO_PUBLISH".equals(status)) {
            preparationService.prepare(intent.writeIntentId(), ACTOR);
            status = currentStatus(intent.writeIntentId());
        }
        if ("PUBLISHING".equals(status)) {
            String publicationId = requirePublicationId(intent.writeIntentId());
            publicationService.publish(publicationId);
        }
        Result result = publishedResult(intent.writeIntentId());
        if (!"PUBLISHED".equals(result.intentStatus())) {
            throw new IllegalStateException("MEITUAN_DWD_NOT_PUBLISHED:" + result.intentStatus());
        }
        return result;
    }

    private String currentStatus(String writeIntentId) {
        String status = jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_write_intent WHERE write_intent_id = ?",
                String.class, writeIntentId);
        if (status == null || status.isBlank()) {
            throw new IllegalStateException("MEITUAN_DWD_WRITE_INTENT_STATUS_MISSING");
        }
        return status;
    }

    private String requirePublicationId(String writeIntentId) {
        List<String> ids = jdbcTemplate.queryForList(
                """
                SELECT publication_id FROM dataset_publication
                WHERE write_intent_id = ?
                ORDER BY created_at DESC
                """,
                String.class, writeIntentId);
        if (ids.isEmpty()) {
            throw new IllegalStateException("MEITUAN_DWD_PUBLICATION_MISSING");
        }
        return ids.getFirst();
    }

    private Result publishedResult(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT i.write_intent_id AS intent_id, i.status AS intent_status,
                       p.publication_id AS publication_id, p.status AS publication_status
                FROM dataset_write_intent i
                LEFT JOIN dataset_publication p ON p.write_intent_id = i.write_intent_id
                WHERE i.write_intent_id = ?
                ORDER BY p.created_at DESC
                """, rs -> {
            if (!rs.next()) {
                throw new IllegalStateException("MEITUAN_DWD_WRITE_INTENT_MISSING");
            }
            return new Result(
                    rs.getString("intent_id"),
                    rs.getString("intent_status"),
                    rs.getString("publication_id"),
                    rs.getString("publication_status"));
        }, writeIntentId);
    }

    static String idempotencyKey(String taskId, String attemptId) {
        return "meituan-dwd-publication-" + taskId + "-" + attemptId;
    }

    private static void validate(Command command) {
        requireText(command.taskId(), "taskId");
        requireText(command.attemptId(), "attemptId");
        requireText(command.eventId(), "eventId");
        requireText(command.pipelineId(), "pipelineId");
        requireText(command.pipelineVersion(), "pipelineVersion");
        requireText(command.inputManifestRef(), "inputManifestRef");
        requireText(command.inputManifestDigest(), "inputManifestDigest");
        if (command.fencingToken() < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
        if (!command.inputManifestDigest().matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalArgumentException("inputManifestDigest must be SHA-256 hex");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record Command(
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String pipelineId,
            String pipelineVersion,
            String inputManifestRef,
            String inputManifestDigest) {
    }

    public record Result(
            String writeIntentId,
            String intentStatus,
            String publicationId,
            String publicationStatus) {
    }
}
