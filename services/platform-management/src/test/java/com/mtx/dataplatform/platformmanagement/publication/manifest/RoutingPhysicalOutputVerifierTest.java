package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RoutingPhysicalOutputVerifierTest {

    @Test
    void routesLocalObjectToTheExistingFileVerifier() {
        LocalFilePhysicalOutputVerifier local = mock(LocalFilePhysicalOutputVerifier.class);
        DorisPhysicalOutputVerifier doris = mock(DorisPhysicalOutputVerifier.class);
        when(local.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.notFound("PHYSICAL_OBJECT_NOT_FOUND")
        );
        RoutingPhysicalOutputVerifier router = new RoutingPhysicalOutputVerifier(local, doris);

        PhysicalOutputVerifier.VerificationResult result = router.verify(request(
                "localobject://task-1/attempt-1/7/3/objects/output.json"
        ));

        assertThat(result.diagnosticCode()).isEqualTo("PHYSICAL_OBJECT_NOT_FOUND");
        verify(local).verify(any());
        verify(doris, never()).verify(any());
    }

    @Test
    void routesDorisLocatorToTheDorisVerifier() {
        LocalFilePhysicalOutputVerifier local = mock(LocalFilePhysicalOutputVerifier.class);
        DorisPhysicalOutputVerifier doris = mock(DorisPhysicalOutputVerifier.class);
        when(doris.verify(any())).thenReturn(
                PhysicalOutputVerifier.VerificationResult.notFound("DORIS_OBJECT_NOT_FOUND")
        );
        RoutingPhysicalOutputVerifier router = new RoutingPhysicalOutputVerifier(local, doris);

        PhysicalOutputVerifier.VerificationResult result = router.verify(request(
                "doris://data_platform_poc/poc_events/task-1/attempt-1/7/3"
        ));

        assertThat(result.diagnosticCode()).isEqualTo("DORIS_OBJECT_NOT_FOUND");
        verify(doris).verify(any());
        verify(local, never()).verify(any());
    }

    @Test
    void doesNotSendAnUnknownSchemeToTheLocalFileVerifier() {
        LocalFilePhysicalOutputVerifier local = mock(LocalFilePhysicalOutputVerifier.class);
        DorisPhysicalOutputVerifier doris = mock(DorisPhysicalOutputVerifier.class);
        RoutingPhysicalOutputVerifier router = new RoutingPhysicalOutputVerifier(local, doris);

        PhysicalOutputVerifier.VerificationResult result = router.verify(request("s3://bucket/object"));

        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("PHYSICAL_LOCATOR_INVALID");
        verify(local, never()).verify(any());
        verify(doris, never()).verify(any());
    }

    @Test
    void keepsLocalObjectRulesAndRejectsMismatchedDorisIdentity() throws Exception {
        LocalFileOutputManifestStore store = new LocalFileOutputManifestStore(
                Files.createTempDirectory("pm-locator-router").toString()
        );
        RoutingAttemptPhysicalLocatorValidator validator = new RoutingAttemptPhysicalLocatorValidator(store);
        String localLocator = "localobject://task-1/attempt-1/7/3/objects/output.json";
        String dorisLocator = "doris://data_platform_poc/poc_events/task-1/attempt-1/7/3";

        assertThat(validator.isAllowedForAttempt(localLocator, "task-1", "attempt-1", 7, 3L)).isTrue();
        assertThat(validator.isAllowedForAttempt(dorisLocator, "task-1", "attempt-1", 7, 3L)).isTrue();
        assertThat(validator.isAllowedForAttempt(dorisLocator, "other-task", "attempt-1", 7, 3L)).isFalse();
        assertThat(validator.isAllowedForAttempt(
                "doris://data_platform_poc/poc_events/task-1", "task-1", "attempt-1", 7, 3L
        )).isFalse();
        assertThat(store.isAllowedForAttempt(localLocator, "task-1", "attempt-1", 7, 3L)).isTrue();
        assertThat(store.isAllowedForAttempt(dorisLocator, "task-1", "attempt-1", 7, 3L)).isFalse();
    }

    @Test
    void sendsUnknownLocatorToTheLocalRuleAndKeepsDorisOffThatPath() {
        LocalFileOutputManifestStore store = mock(LocalFileOutputManifestStore.class);
        when(store.isAllowedForAttempt(anyString(), anyString(), anyString(), anyLong(), isNull())).thenReturn(false);
        RoutingAttemptPhysicalLocatorValidator validator = new RoutingAttemptPhysicalLocatorValidator(store);

        assertThat(validator.isAllowedForAttempt("https://example.com/object", "task-1", "attempt-1", 7, null))
                .isFalse();
        verify(store).isAllowedForAttempt(eq("https://example.com/object"), eq("task-1"), eq("attempt-1"), eq(7L), isNull());
        verify(store, never()).isAllowedForAttempt(
                eq("doris://data_platform_poc/poc_events/task-1/attempt-1/7/3"),
                any(), any(), anyLong(), any()
        );
    }

    private static PhysicalOutputVerifier.VerificationRequest request(String locator) {
        return new PhysicalOutputVerifier.VerificationRequest(
                "task-1",
                "attempt-1",
                7,
                3L,
                "manifest-1",
                "a".repeat(64),
                new OutputManifest.Member(
                        "output.json",
                        "worker-output",
                        OutputManifest.ObjectKind.OBJECT,
                        locator,
                        "sha256:" + "b".repeat(64),
                        "c".repeat(64),
                        "d".repeat(64),
                        null,
                        4L
                )
        );
    }
}
