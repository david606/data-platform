package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderReadModel;
import com.mtx.dataplatform.platformmanagement.publication.manifest.ManifestRegistrationService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunCompletionService;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunExecutionCoordinator;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunLifecycleService;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ODS 自动发布编排的状态推进与失败关闭语义。
 *
 * <p>只替换外部协作者（Task Control 客户端与五个既有发布服务），因此可以精确断言
 * 「哪一步被调用、哪一步被跳过」，覆盖失败不误发布与幂等不重复发布。</p>
 */
@ExtendWith(MockitoExtension.class)
class MeituanOdsPublicationServiceTest {

    private static final String TASK = "ods-task-1";
    private static final String ATTEMPT = "ods-attempt-1";
    private static final String MANIFEST_REF = "localmanifest://ods-task-1/ods-attempt-1/1/1/manifest.json";

    @Mock private WriteIntentService writeIntentService;
    @Mock private ManifestRegistrationService manifestRegistrationService;
    @Mock private OutputManifestResolver manifestResolver;
    @Mock private ValidationRunExecutionCoordinator validationCoordinator;
    @Mock private DatasetPublicationPreparationService preparationService;
    @Mock private DatasetPublicationService publicationService;
    @Mock private TaskControlAcceptedExecutionResultClient taskControlClient;
    @Mock private JdbcTemplate jdbcTemplate;

    private MeituanOdsPublicationService service;

    @BeforeEach
    void setUp() {
        service = new MeituanOdsPublicationService(
                writeIntentService, manifestRegistrationService, manifestResolver,
                validationCoordinator, preparationService, publicationService,
                taskControlClient, jdbcTemplate);
    }

    @Test
    void openIntentRunsManifestValidationPrepareAndPublish() {
        stubAccepted("SUCCEEDED");
        stubNoExistingIntent();
        stubIntentCreation("intent-1");
        when(manifestResolver.resolve(MANIFEST_REF))
                .thenReturn(new OutputManifestResolver.ResolvedOutputManifest("<manifest/>".getBytes(), null));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("OPEN", "OUTPUT_REGISTERED", "READY_TO_PUBLISH", "PUBLISHING");
        when(validationCoordinator.execute(any()))
                .thenReturn(validationPassed());
        when(jdbcTemplate.queryForList(contains("SELECT publication_id"), eq(String.class), eq("intent-1")))
                .thenReturn(java.util.List.of("publication-1"));
        stubPublishedResult();

        MeituanOdsPublicationService.Result result = service.publishSucceededObservation(command());

        assertThat(result.intentStatus()).isEqualTo("PUBLISHED");
        assertThat(result.publicationStatus()).isEqualTo("COMMITTED");
        ArgumentCaptor<ManifestRegistrationService.RegisterManifestCommand> registration =
                ArgumentCaptor.forClass(ManifestRegistrationService.RegisterManifestCommand.class);
        verify(manifestRegistrationService).register(registration.capture());
        // Manifest 摘要必须是对 Manifest 原始字节的 SHA-256，而不是 Worker resultDigest。
        assertThat(registration.getValue().manifestDigest())
                .isEqualTo(HexFormat.of().formatHex(sha256("<manifest/>".getBytes())));
        verify(preparationService).prepare("intent-1", MeituanOdsPublicationService.ACTOR);
        verify(publicationService).publish("publication-1");
    }

    @Test
    void failedAcceptedResultIsNeverPublished() {
        stubAccepted("FAILED");

        assertThatThrownBy(() -> service.publishSucceededObservation(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_ODS_ACCEPTED_RESULT_NOT_SUCCEEDED");

        verify(writeIntentService, never()).create(any());
        verify(manifestRegistrationService, never()).register(any());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void missingAcceptedResultIsNeverPublished() {
        when(taskControlClient.findAccepted(TASK, ATTEMPT, 1L, "event-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.publishSucceededObservation(command()))
                .isInstanceOf(WriteIntentService.AcceptedExecutionResultNotFoundException.class);

        verify(writeIntentService, never()).create(any());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void validationNotPassedDoesNotPrepareOrPublish() {
        stubAccepted("SUCCEEDED");
        stubNoExistingIntent();
        stubIntentCreation("intent-1");
        when(manifestResolver.resolve(MANIFEST_REF))
                .thenReturn(new OutputManifestResolver.ResolvedOutputManifest("<manifest/>".getBytes(), null));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("OPEN", "OUTPUT_REGISTERED");
        when(validationCoordinator.execute(any())).thenReturn(validationFailed());

        assertThatThrownBy(() -> service.publishSucceededObservation(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_ODS_VALIDATION_NOT_PASSED");

        verify(preparationService, never()).prepare(anyString(), anyString());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void publishedIntentIsNotCreatedOrPublishedAgain() {
        stubAccepted("SUCCEEDED");
        when(writeIntentService.findByExecution(OdsMeituanOrderReadModel.DATASET_ID, TASK, ATTEMPT))
                .thenReturn(Optional.of(intent("intent-1", "PUBLISHED")));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("PUBLISHED");
        stubPublishedResult();

        MeituanOdsPublicationService.Result result = service.publishSucceededObservation(command());

        assertThat(result.intentStatus()).isEqualTo("PUBLISHED");
        verify(writeIntentService, never()).create(any());
        verify(manifestRegistrationService, never()).register(any());
        verify(validationCoordinator, never()).execute(any());
        verify(preparationService, never()).prepare(anyString(), anyString());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void conflictedIntentIsNotTreatedAsPublished() {
        stubAccepted("SUCCEEDED");
        when(writeIntentService.findByExecution(OdsMeituanOrderReadModel.DATASET_ID, TASK, ATTEMPT))
                .thenReturn(Optional.of(intent("intent-1", "CONFLICTED")));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("CONFLICTED");
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanOdsPublicationService.Result(
                        "intent-1", "CONFLICTED", "publication-1", "CONFLICTED"));

        assertThatThrownBy(() -> service.publishSucceededObservation(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_ODS_NOT_PUBLISHED");

        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void intentCreationUsesOdsContractAndDeterministicIdempotencyKey() {
        stubAccepted("SUCCEEDED");
        stubNoExistingIntent();
        stubIntentCreation("intent-1");
        when(manifestResolver.resolve(MANIFEST_REF))
                .thenReturn(new OutputManifestResolver.ResolvedOutputManifest("<manifest/>".getBytes(), null));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("OPEN", "OUTPUT_REGISTERED", "READY_TO_PUBLISH", "PUBLISHING");
        when(validationCoordinator.execute(any())).thenReturn(validationPassed());
        when(jdbcTemplate.queryForList(contains("SELECT publication_id"), eq(String.class), eq("intent-1")))
                .thenReturn(java.util.List.of("publication-1"));
        stubPublishedResult();

        service.publishSucceededObservation(command());

        ArgumentCaptor<WriteIntentService.CreateWriteIntentCommand> captor =
                ArgumentCaptor.forClass(WriteIntentService.CreateWriteIntentCommand.class);
        verify(writeIntentService).create(captor.capture());
        WriteIntentService.CreateWriteIntentCommand created = captor.getValue();
        assertThat(created.datasetId()).isEqualTo(OdsMeituanOrderReadModel.DATASET_ID);
        assertThat(created.contractId()).isEqualTo(OdsMeituanOrderReadModel.CONTRACT_ID);
        assertThat(created.outputSchemaVersion()).isEqualTo(OdsMeituanOrderReadModel.SCHEMA_VERSION);
        assertThat(created.callerScope()).isEqualTo(MeituanOdsPublicationService.CALLER_SCOPE);
        assertThat(created.idempotencyKey())
                .isEqualTo(MeituanOdsPublicationService.idempotencyKey(TASK, ATTEMPT));
        assertThat(created.idempotencyKey().length()).isLessThanOrEqualTo(128);
    }

    private void stubAccepted(String outcome) {
        when(taskControlClient.findAccepted(TASK, ATTEMPT, 1L, "event-1"))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        TASK, ATTEMPT, 1L, "event-1", outcome, MANIFEST_REF,
                        "d".repeat(64), null, null, LocalDateTime.parse("2026-12-31T03:19:11"))));
    }

    private void stubNoExistingIntent() {
        when(writeIntentService.findByExecution(OdsMeituanOrderReadModel.DATASET_ID, TASK, ATTEMPT))
                .thenReturn(Optional.empty());
    }

    private void stubIntentCreation(String intentId) {
        when(writeIntentService.create(any())).thenReturn(intent(intentId, "OPEN"));
    }

    private void stubPublishedResult() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanOdsPublicationService.Result(
                        "intent-1", "PUBLISHED", "publication-1", "COMMITTED"));
    }

    private static WriteIntentService.WriteIntentResult intent(String intentId, String status) {
        return new WriteIntentService.WriteIntentResult(
                intentId, OdsMeituanOrderReadModel.DATASET_ID, TASK, ATTEMPT, 1L, "event-1",
                2L, "version-old", status, LocalDateTime.parse("2026-12-31T03:20:00"));
    }

    private static ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted validationPassed() {
        return new ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted(
                new ValidationRunLifecycleService.ValidationRunStarted(
                        "run-1", "intent-1", "manifest-1", "DATA_PLATFORM_POC", "1",
                        "token-1", LocalDateTime.parse("2026-12-31T03:20:00")),
                new ValidationRunCompletionService.ValidationRunCompleted(
                        "run-1", "intent-1", "PASSED", "READY_TO_PUBLISH", 1, 1, 0, 0));
    }

    private static ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted validationFailed() {
        return new ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted(
                new ValidationRunLifecycleService.ValidationRunStarted(
                        "run-1", "intent-1", "manifest-1", "DATA_PLATFORM_POC", "1",
                        "token-1", LocalDateTime.parse("2026-12-31T03:20:00")),
                new ValidationRunCompletionService.ValidationRunCompleted(
                        "run-1", "intent-1", "FAILED", "OUTPUT_REGISTERED", 1, 0, 1, 0));
    }

    private static MeituanOdsPublicationService.Command command() {
        return new MeituanOdsPublicationService.Command(
                TASK, ATTEMPT, 1L, "event-1",
                "203cdb3f-0a84-430a-9973-c227736524e2", "v1",
                "ingestion-record/2bc58ce7-50b3-4d47-8b91-aace0a87fd0b/raw-payload",
                "c".repeat(64));
    }

    private static byte[] sha256(byte[] content) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(content);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
