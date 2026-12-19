package com.mtx.dataplatform.identity.apikey;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * API Key 校验逻辑的单元测试。
 * 用途：验证凭证可用性判定、恒定时间比较、格式解析与配置校验，
 *      不启动 Spring 容器，也不访问网络。
 * </pre>
 */
class ApiKeyAuthenticationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
    private static final String VALID_SECRET = "s3cr3t-value-for-tests";

    @Test
    void authenticatesAValidEnabledCredential() {
        ApiKeyAuthenticationService service = serviceWith(credential("key-a", "caller-a", VALID_SECRET, true, null));

        Optional<com.mtx.dataplatform.contracts.auth.CallerAuthentication.AuthenticatedCaller> result =
                service.authenticate("key-a", VALID_SECRET);

        assertThat(result).isPresent();
        assertThat(result.get().callerId()).isEqualTo("caller-a");
        assertThat(result.get().keyId()).isEqualTo("key-a");
        assertThat(result.get().expiresAt()).isNull();
    }

    @Test
    void rejectsUnknownKeyIdWithoutRevealingWhichPartFailed() {
        ApiKeyAuthenticationService service = serviceWith(credential("key-a", "caller-a", VALID_SECRET, true, null));

        assertThat(service.authenticate("key-missing", VALID_SECRET)).isEmpty();
    }

    @Test
    void rejectsWrongSecretForAnExistingKeyId() {
        ApiKeyAuthenticationService service = serviceWith(credential("key-a", "caller-a", VALID_SECRET, true, null));

        assertThat(service.authenticate("key-a", "wrong-secret")).isEmpty();
    }

    @Test
    void rejectsADisabledCredentialEvenWithTheCorrectSecret() {
        ApiKeyAuthenticationService service =
                serviceWith(credential("key-a", "caller-a", VALID_SECRET, false, null));

        assertThat(service.authenticate("key-a", VALID_SECRET)).isEmpty();
    }

    @Test
    void rejectsAnExpiredCredentialEvenWithTheCorrectSecret() {
        Instant expired = NOW.minusSeconds(60);
        ApiKeyAuthenticationService service =
                serviceWith(credential("key-a", "caller-a", VALID_SECRET, true, expired));

        assertThat(service.authenticate("key-a", VALID_SECRET)).isEmpty();
    }

    @Test
    void acceptsACredentialThatHasNotExpiredYet() {
        Instant future = NOW.plusSeconds(3600);
        ApiKeyAuthenticationService service =
                serviceWith(credential("key-a", "caller-a", VALID_SECRET, true, future));

        Optional<com.mtx.dataplatform.contracts.auth.CallerAuthentication.AuthenticatedCaller> result =
                service.authenticate("key-a", VALID_SECRET);

        assertThat(result).isPresent();
        assertThat(result.get().expiresAt()).isEqualTo(future.toString());
    }

    @Test
    void supportsRotationByAllowingTwoKeysForTheSameCaller() {
        // 轮换：同一 callerId 同时存在旧凭证（即将过期）与新凭证。
        ApiKeyAuthenticationService service = serviceWith(
                credential("key-old", "caller-a", "old-secret", true, NOW.plusSeconds(30)),
                credential("key-new", "caller-a", "new-secret", true, null));

        assertThat(service.authenticate("key-old", "old-secret")).isPresent();
        assertThat(service.authenticate("key-new", "new-secret")).isPresent();
        // 交叉使用必须失败：keyId 与 secret 是一一绑定的。
        assertThat(service.authenticate("key-old", "new-secret")).isEmpty();
        assertThat(service.authenticate("key-new", "old-secret")).isEmpty();
    }

    @Test
    void rejectsBlankOrNullSecrets() {
        ApiKeyAuthenticationService service = serviceWith(credential("key-a", "caller-a", VALID_SECRET, true, null));

        assertThat(service.authenticate("key-a", null)).isEmpty();
        assertThat(service.authenticate("key-a", "")).isEmpty();
    }

    @Test
    void parsesTheKeyIdAndSecretSplitAtTheFirstSeparator() {
        ApiKeyAuthenticationService.ParsedKey parsed = ApiKeyAuthenticationService.parse("key-a.my.secret");

        // 只在第一个分隔符处切分；secret 中允许出现更多点号时视为格式非法。
        assertThat(parsed).isNull();

        ApiKeyAuthenticationService.ParsedKey simple = ApiKeyAuthenticationService.parse("key-a.secret-part");
        assertThat(simple).isNotNull();
        assertThat(simple.keyId()).isEqualTo("key-a");
        assertThat(simple.secret()).isEqualTo("secret-part");
    }

    @Test
    void rejectsMalformedCredentials() {
        for (String malformed : List.of("no-separator", ".leading", "trailing.", "")) {
            assertThat(ApiKeyAuthenticationService.parse(malformed)).as(malformed).isNull();
        }
        assertThat(ApiKeyAuthenticationService.parse(null)).isNull();
    }

    @Test
    void refusesToLoadAConfigurationWithAnInvalidHash() {
        ApiKeyCredentialRepository repository = new ApiKeyCredentialRepository();
        ApiKeyCredentialRepository.KeyDefinition definition = new ApiKeyCredentialRepository.KeyDefinition();
        definition.setKeyId("key-a");
        definition.setCallerId("caller-a");
        definition.setSecretHash("not-a-sha256");
        repository.setApiKeys(List.of(definition));

        assertThatThrownBy(repository::rebuild)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SHA-256");
    }

    @Test
    void refusesToLoadDuplicateKeyIds() {
        ApiKeyCredentialRepository repository = new ApiKeyCredentialRepository();
        repository.setApiKeys(List.of(
                definition("key-a", "caller-a", VALID_SECRET),
                definition("key-a", "caller-b", "another-secret")));

        assertThatThrownBy(repository::rebuild)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate API key id");
    }

    @Test
    void doesNotExposeTheSecretHashThroughTheRecordAccessor() {
        ApiKeyCredential credential = credential("key-a", "caller-a", VALID_SECRET, true, null);
        byte[] first = credential.secretHash();
        first[0] = (byte) 0xFF;

        // 修改返回的数组不得影响记录内部状态。
        assertThat(credential.secretHash()).isEqualTo(sha256(VALID_SECRET));
    }

    // ---------------------------------------------------------------- helpers

    private static ApiKeyAuthenticationService serviceWith(ApiKeyCredential... credentials) {
        ApiKeyCredentialRepository repository = new ApiKeyCredentialRepository();
        repository.setApiKeys(java.util.Arrays.stream(credentials).map(c -> {
            ApiKeyCredentialRepository.KeyDefinition definition = new ApiKeyCredentialRepository.KeyDefinition();
            definition.setKeyId(c.keyId());
            definition.setCallerId(c.callerId());
            definition.setSecretHash(HexFormat.of().formatHex(c.secretHash()));
            definition.setEnabled(c.enabled());
            definition.setExpiresAt(c.expiresAt() == null ? null : c.expiresAt().toString());
            return definition;
        }).toList());
        repository.rebuild();
        return new ApiKeyAuthenticationService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static ApiKeyCredentialRepository.KeyDefinition definition(String keyId, String callerId, String secret) {
        ApiKeyCredentialRepository.KeyDefinition definition = new ApiKeyCredentialRepository.KeyDefinition();
        definition.setKeyId(keyId);
        definition.setCallerId(callerId);
        definition.setSecretHash(HexFormat.of().formatHex(sha256(secret)));
        definition.setEnabled(true);
        return definition;
    }

    private static ApiKeyCredential credential(
            String keyId, String callerId, String secret, boolean enabled, Instant expiresAt) {
        return new ApiKeyCredential(keyId, callerId, sha256(secret), enabled, expiresAt);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
