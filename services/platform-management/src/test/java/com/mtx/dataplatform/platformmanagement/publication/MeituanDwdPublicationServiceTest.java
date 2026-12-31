package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderReadModel;
import com.mtx.dataplatform.platformmanagement.publication.manifest.ManifestRegistrationService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver;
import com.mtx.dataplatform.platformmanagement.publication.validation.ValidationRunExecutionCoordinator;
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

@ExtendWith(MockitoExtension.class)
class MeituanDwdPublicationServiceTest {

    @Mock private WriteIntentService writeIntentService;
    @Mock private ManifestRegistrationService manifestRegistrationService;
    @Mock private OutputManifestResolver manifestResolver;
    @Mock private ValidationRunExecutionCoordinator validationCoordinator;
    @Mock private DatasetPublicationPreparationService preparationService;
    @Mock private DatasetPublicationService publicationService;
    @Mock private TaskControlAcceptedExecutionResultClient taskControlClient;
    @Mock private JdbcTemplate jdbcTemplate;

    private MeituanDwdPublicationService service;

    @BeforeEach
    void setUp() {
        service = new MeituanDwdPublicationService(
                writeIntentService, manifestRegistrationService, manifestResolver,
                validationCoordinator, preparationService, publicationService,
                taskControlClient, jdbcTemplate);
    }

    @Test
    void publishedIntentIsNotCreatedAgain() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(accepted()));
        WriteIntentService.WriteIntentResult existing = new WriteIntentService.WriteIntentResult(
                "intent-1", DwdMeituanOrderReadModel.DATASET_ID, "t1", "a1", 1L, "e1",
                2L, "version-old", "PUBLISHED", LocalDateTime.parse("2026-12-31T02:00:00"));
        when(writeIntentService.findByExecution(DwdMeituanOrderReadModel.DATASET_ID, "t1", "a1"))
                .thenReturn(Optional.of(existing));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("PUBLISHED");
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanDwdPublicationService.Result(
                        "intent-1", "PUBLISHED", "publication-1", "COMMITTED"));

        MeituanDwdPublicationService.Result result = service.publishSucceededTransform(command());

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
                "intent-1", DwdMeituanOrderReadModel.DATASET_ID, "t1", "a1", 1L, "e1",
                2L, "version-old", "PUBLISHED", LocalDateTime.parse("2026-12-31T02:00:00"));
        when(writeIntentService.findByExecution(DwdMeituanOrderReadModel.DATASET_ID, "t1", "a1"))
                .thenReturn(Optional.of(existing));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("PUBLISHED");
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanDwdPublicationService.Result(
                        "intent-1", "PUBLISHED", "publication-1", "COMMITTED"));

        service.publishSucceededTransform(command());
        service.publishSucceededTransform(command());

        verify(writeIntentService, never()).create(any());
    }

    @Test
    void conflictedIntentIsNotTreatedAsPublished() {
        when(taskControlClient.findAccepted("t1", "a1", 1L, "e1"))
                .thenReturn(Optional.of(accepted()));
        WriteIntentService.WriteIntentResult existing = new WriteIntentService.WriteIntentResult(
                "intent-1", DwdMeituanOrderReadModel.DATASET_ID, "t1", "a1", 1L, "e1",
                2L, "version-old", "CONFLICTED", LocalDateTime.parse("2026-12-31T02:00:00"));
        when(writeIntentService.findByExecution(DwdMeituanOrderReadModel.DATASET_ID, "t1", "a1"))
                .thenReturn(Optional.of(existing));
        when(jdbcTemplate.queryForObject(contains("SELECT status"), eq(String.class), eq("intent-1")))
                .thenReturn("CONFLICTED");
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq("intent-1")))
                .thenReturn(new MeituanDwdPublicationService.Result(
                        "intent-1", "CONFLICTED", "publication-1", "CONFLICTED"));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_DWD_NOT_PUBLISHED");
        verify(writeIntentService, never()).create(any());
        verify(publicationService, never()).publish(anyString());
    }

    private static MeituanDwdPublicationService.Command command() {
        return new MeituanDwdPublicationService.Command(
                "t1", "a1", 1L, "e1",
                "203cdb3f-0a84-430a-9973-c227736524e2", "v1",
                "ods-row://ods_meituan_order/t/a/1/1",
                "c".repeat(64));
    }

    private static AcceptedExecutionResult accepted() {
        return new AcceptedExecutionResult(
                "t1", "a1", 1L, "e1", "SUCCEEDED",
                "localmanifest://t1/a1/1/1/manifest.json",
                "d".repeat(64), null, null, LocalDateTime.parse("2026-12-31T02:07:46"));
    }
}
