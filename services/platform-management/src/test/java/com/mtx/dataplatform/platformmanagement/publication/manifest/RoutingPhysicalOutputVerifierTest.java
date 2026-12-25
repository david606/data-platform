package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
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
        RoutingAttemptPhysicalLocatorValidator validator = new RoutingAttemptPhysicalLocatorValidator(
                store, DorisVerifierTestFactory.registry(mock(JdbcTemplate.class)));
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
        RoutingAttemptPhysicalLocatorValidator validator = new RoutingAttemptPhysicalLocatorValidator(
                store, DorisVerifierTestFactory.registry(mock(JdbcTemplate.class)));

        assertThat(validator.isAllowedForAttempt("https://example.com/object", "task-1", "attempt-1", 7, null))
                .isFalse();
        verify(store).isAllowedForAttempt(eq("https://example.com/object"), eq("task-1"), eq("attempt-1"), eq(7L), isNull());
        verify(store, never()).isAllowedForAttempt(
                eq("doris://data_platform_poc/poc_events/task-1/attempt-1/7/3"),
                any(), any(), anyLong(), any()
        );
    }

    /**
     * 未注册表必须被定位符校验拒绝，而不是被放行。
     *
     * <p>白名单由插件注册表派生后，这条边界仍然成立：只有已注册插件的表与旧版回退表
     * 才能通过 {@code doris://} 定位符校验。</p>
     */
    @Test
    void rejectsDorisLocatorForATableThatHasNoRegisteredPlugin() {
        LocalFileOutputManifestStore store = mock(LocalFileOutputManifestStore.class);
        RoutingAttemptPhysicalLocatorValidator validator = new RoutingAttemptPhysicalLocatorValidator(
                store, DorisVerifierTestFactory.registry(mock(JdbcTemplate.class)));

        assertThat(validator.isAllowedForAttempt(
                "doris://data_platform_poc/ads_not_registered/task-1/attempt-1/7/3",
                "task-1", "attempt-1", 7, 3L)).isFalse();
        // 已注册表仍然通过，证明上面的拒绝来自白名单而不是整体失效。
        assertThat(validator.isAllowedForAttempt(
                "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/3",
                "task-1", "attempt-1", 7, 3L)).isTrue();
    }

    /**
     * 路由构造的 Doris 核验器必须携带容器内的插件注册表。
     *
     * <p>这是 I-2 抽取后引入的回归点：若路由用无参插件集合构造核验器，
     * 所有按表插件都会缺席，每张表都会静默退化为旧版 {@code poc_events} 回退核验，
     * 等于绕过按表证据校验而不报错。此测试锁定该行为。</p>
     */
    @Test
    void routesDorisLocatorThroughRegisteredPluginsRatherThanTheLegacyFallback() {
        LocalFilePhysicalOutputVerifier local = mock(LocalFilePhysicalOutputVerifier.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PhysicalOutputVerifierPluginRegistry registry =
                new PhysicalOutputVerifierPluginRegistry(DorisVerifierTestFactory.allPlugins(jdbc));
        RoutingPhysicalOutputVerifier router = new RoutingPhysicalOutputVerifier(
                local, providerOf(mock(DataSource.class)), providerOf(registry));

        // poc_events 定位符 → 旧版核验，查询失败即 INDETERMINATE（证明真的执行了核验而非空转）。
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.DataRetrievalFailureException("doris down"));
        PhysicalOutputVerifier.VerificationResult legacy = router.verify(request(
                "doris://data_platform_poc/poc_events/task-1/attempt-1/7/3"));
        assertThat(legacy.diagnosticCode()).isEqualTo("DORIS_QUERY_FAILED");

        // ods_order_poc 定位符 → 必须是按表插件，而不是旧版回退。
        // 旧版回退会返回 DORIS_QUERY_FAILED；按表插件先校验 Manifest 证据完整性，
        // 因此返回自己的证据缺失码 —— 两者可区分，足以证明插件确实在场。
        PhysicalOutputVerifier.VerificationResult table = router.verify(request(
                "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/3"));
        assertThat(table.diagnosticCode()).isEqualTo("DORIS_ODS_ORDER_MANIFEST_EVIDENCE_INVALID");
    }

    private static <T> org.springframework.beans.factory.ObjectProvider<T> providerOf(T value) {
        return new org.springframework.beans.factory.ObjectProvider<>() {
            @Override
            public T getObject() {
                return value;
            }

            @Override
            public T getObject(Object... args) {
                return value;
            }

            @Override
            public T getIfAvailable() {
                return value;
            }

            @Override
            public T getIfUnique() {
                return value;
            }
        };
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
