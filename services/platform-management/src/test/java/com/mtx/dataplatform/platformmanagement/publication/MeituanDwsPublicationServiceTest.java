package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyReadModel;
import com.mtx.dataplatform.platformmanagement.publication.manifest.ManifestRegistrationService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunCompletionService;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunExecutionCoordinator;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunLifecycleService;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.time.LocalDateTime;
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
 * DWS 发布编排的分支语义：已发布不再重建、非 SUCCEEDED 拒绝、
 * Validation 非 PASSED 不得推进到 Prepare / Publish。
 *
 * <p>真实发布事务由 {@code MeituanDwsPublicationServiceIntegrationTest} 覆盖，
 * 本类只验证编排在各状态下的分支选择。</p>
 */
@ExtendWith(MockitoExtension.class)
class MeituanDwsPublicationServiceTest {

    @Mock private WriteIntentService writeIntentService;
    @Mock private ManifestRegistrationService manifestRegistrationService;
    @Mock private OutputManifestResolver manifestResolver;
    @Mock private ValidationRunExecutionCoordinator validationCoordinator;
    @Mock private DatasetPublicationPreparationService preparationService;
    @Mock private DatasetPublicationService publicationService;
    @Mock private TaskControlAcceptedExecutionResultClient taskControlClient;
    @Mock private JdbcTemplate jdbcTemplate;

    private MeituanDwsPublicationService service;

    @BeforeEach
    void setUp() {
        service = new MeituanDwsPublicationService(
                writeIntentService, manifestRegistrationService, manifestResolver,
                validationCoordinator, preparationService, publicationService,
                taskControlClient, jdbcTemplate);
    }

    @Test
    void publishedIntentIsNotCreatedAgain() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(accepted()));
        WriteIntentService.WriteIntentResult existing = new WriteIntentService.WriteIntentResult(
                "intent-1", MeituanDwsPublicationService.DATASET_ID, "t1", "a1", 1L, "e1",
                2L, "version-old", "PUBLISHED", LocalDateTime.parse("2026-12-31T02:00:00"));
        when(writeIntentService.findByExecution(MeituanDwsPublicationService.DATASET_ID, "t1", "a1"))
                .thenReturn(Optional.of(existing));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("PUBLISHED");
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanDwsPublicationService.Result(
                        "intent-1", "PUBLISHED", "publication-1", "COMMITTED"));

        MeituanDwsPublicationService.Result result = service.publishSucceededTransform(command());

        assertThat(result.intentStatus()).isEqualTo("PUBLISHED");
        verify(writeIntentService, never()).create(any());
        verify(manifestRegistrationService, never()).register(any());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void existingIntentForSameExecutionIsNotCreatedAgain() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(accepted()));
        WriteIntentService.WriteIntentResult existing = new WriteIntentService.WriteIntentResult(
                "intent-1", MeituanDwsPublicationService.DATASET_ID, "t1", "a1", 1L, "e1",
                0L, null, "PUBLISHED", LocalDateTime.parse("2026-12-31T02:00:00"));
        when(writeIntentService.findByExecution(MeituanDwsPublicationService.DATASET_ID, "t1", "a1"))
                .thenReturn(Optional.of(existing));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("PUBLISHED");
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanDwsPublicationService.Result(
                        "intent-1", "PUBLISHED", "publication-1", "COMMITTED"));

        service.publishSucceededTransform(command());

        verify(writeIntentService, never()).create(any());
    }

    @Test
    void failedAcceptedResultIsRejectedBeforeAnyIntentWork() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        "t1", "a1", 1L, "e1", "FAILED", null, null,
                        "TRANSFORM_VALIDATION", "MEITUAN_DWS_INPUT_INVALID", LocalDateTime.now())));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_DWS_ACCEPTED_RESULT_NOT_SUCCEEDED");

        verify(writeIntentService, never()).create(any());
    }

    @Test
    void missingAcceptedResultIsRejected() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(WriteIntentService.AcceptedExecutionResultNotFoundException.class);

        verify(writeIntentService, never()).create(any());
    }

    @Test
    void missingOutputManifestIsRejected() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        "t1", "a1", 1L, "e1", "SUCCEEDED", null,
                        "d".repeat(64), null, null, LocalDateTime.now())));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_DWS_OUTPUT_MANIFEST_MISSING");
    }

    @Test
    void validationNotPassedNeverPreparesOrPublishes() {
        stubExistingIntent();
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("OUTPUT_REGISTERED");
        when(validationCoordinator.execute(any()))
                .thenReturn(new ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted(
                        new ValidationRunLifecycleService.ValidationRunStarted(
                                "run-1", "intent-1", "manifest-1", "DATA_PLATFORM_POC", "1",
                                "token-1", LocalDateTime.now()),
                        new ValidationRunCompletionService.ValidationRunCompleted(
                                "run-1", "intent-1", "FAILED", "REJECTED", 1, 0, 1, 0)));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_DWS_VALIDATION_NOT_PASSED:FAILED");

        verify(preparationService, never()).prepare(anyString(), anyString());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void indeterminateValidationNeverPreparesOrPublishes() {
        stubExistingIntent();
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("OUTPUT_REGISTERED");
        when(validationCoordinator.execute(any()))
                .thenReturn(new ValidationRunExecutionCoordinator.ValidationRunExecutionCompleted(
                        new ValidationRunLifecycleService.ValidationRunStarted(
                                "run-1", "intent-1", "manifest-1", "DATA_PLATFORM_POC", "1",
                                "token-1", LocalDateTime.now()),
                        new ValidationRunCompletionService.ValidationRunCompleted(
                                "run-1", "intent-1", "INDETERMINATE", "OUTPUT_REGISTERED", 1, 0, 0, 1)));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_DWS_VALIDATION_NOT_PASSED:INDETERMINATE");

        verify(preparationService, never()).prepare(anyString(), anyString());
        verify(publicationService, never()).publish(anyString());
    }

    @Test
    void idempotencyKeyIsDeterministicAndLayerScoped() {
        assertThat(MeituanDwsPublicationService.idempotencyKey("t1", "a1"))
                .isEqualTo(MeituanDwsPublicationService.idempotencyKey("t1", "a1"))
                .isEqualTo("meituan-dws-publication-t1-a1");
    }

    @Test
    void blankCommandFieldsAreRejected() {
        MeituanDwsPublicationService.Command invalid = new MeituanDwsPublicationService.Command(
                "", "a1", 1L, "e1", "p", "v1",
                "dws-window://2026-12-23", "c".repeat(64));

        assertThatThrownBy(() -> service.publishSucceededTransform(invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("taskId");
    }

    @Test
    void nonSha256InputDigestIsRejected() {
        MeituanDwsPublicationService.Command invalid = new MeituanDwsPublicationService.Command(
                "t1", "a1", 1L, "e1", "p", "v1",
                "dws-window://2026-12-23", "not-a-digest");

        assertThatThrownBy(() -> service.publishSucceededTransform(invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("inputManifestDigest");
    }

    @Test
    void targetDatasetIsFixedToDwsAndCannotBeReplacedByTheRequest() {
        // Command 不含 datasetId：调用方无法把 DWS 发布重定向到其它数据集。
        assertThat(MeituanDwsPublicationService.DATASET_ID)
                .isEqualTo(DwsMeituanOrderStatusDailyReadModel.DATASET_ID);
        assertThat(MeituanDwsPublicationService.CALLER_SCOPE)
                .isEqualTo("meituan-dws-auto")
                .isNotEqualTo(MeituanDimPublicationService.CALLER_SCOPE)
                .isNotEqualTo(MeituanDwdPublicationService.CALLER_SCOPE);
    }

    private void stubExistingIntent() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(accepted()));
        WriteIntentService.WriteIntentResult existing = new WriteIntentService.WriteIntentResult(
                "intent-1", MeituanDwsPublicationService.DATASET_ID, "t1", "a1", 1L, "e1",
                0L, null, "OUTPUT_REGISTERED", LocalDateTime.parse("2026-12-31T02:00:00"));
        when(writeIntentService.findByExecution(MeituanDwsPublicationService.DATASET_ID, "t1", "a1"))
                .thenReturn(Optional.of(existing));
    }

    private static AcceptedExecutionResult accepted() {
        return new AcceptedExecutionResult(
                "t1", "a1", 1L, "e1", "SUCCEEDED",
                "localmanifest://t1/a1/1/1/manifest.json",
                "d".repeat(64), null, null, LocalDateTime.now());
    }

    private static MeituanDwsPublicationService.Command command() {
        return new MeituanDwsPublicationService.Command(
                "t1", "a1", 1L, "e1", "pipeline-1", "v1",
                "dws-window://2026-12-23", "c".repeat(64));
    }
}
