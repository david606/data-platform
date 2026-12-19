package com.mtx.dataplatform.identity.security;

import java.io.InputStream;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.List;

import javax.sql.DataSource;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.http.MediaType;

/**
 * Identity 的 OAuth2 授权服务器与 JWT Resource Server 配置。
 * 签名密钥必须由部署 Secret 提供，启动时缺失或无法读取即失败，不生成临时密钥。
 */
@Configuration
@EnableWebSecurity
@ConditionalOnProperty(prefix = "identity.security", name = "enabled", havingValue = "true", matchIfMissing = true)
public class IdentitySecurityConfiguration {

    @Bean
    PasswordEncoder identityPasswordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    RegisteredClientRepository registeredClientRepository(DataSource dataSource) {
        return new JdbcRegisteredClientRepository(new JdbcTemplate(dataSource));
    }

    @Bean
    OAuth2AuthorizationService authorizationService(DataSource dataSource, RegisteredClientRepository clients) {
        return new JdbcOAuth2AuthorizationService(new JdbcTemplate(dataSource), clients);
    }

    @Bean
    OAuth2AuthorizationConsentService authorizationConsentService(
            DataSource dataSource, RegisteredClientRepository clients) {
        return new JdbcOAuth2AuthorizationConsentService(new JdbcTemplate(dataSource), clients);
    }

    @Bean
    JWKSource<SecurityContext> jwkSource(
            @Value("${identity.security.jwk.private-key-location}") Resource privateKeyResource,
            @Value("${identity.security.jwk.public-key-location}") Resource publicKeyResource) {
        try (InputStream privateStream = privateKeyResource.getInputStream();
             InputStream publicStream = publicKeyResource.getInputStream()) {
            RSAPrivateKey privateKey = RsaKeyConverters.pkcs8().convert(privateStream);
            RSAPublicKey publicKey = RsaKeyConverters.x509().convert(publicStream);
            if (privateKey == null || publicKey == null) {
                throw new IllegalStateException("Identity RSA key material is incomplete");
            }
            String keyId = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded()));
            RSAKey signingKey = new RSAKey.Builder(publicKey).privateKey(privateKey).keyID(keyId).build();
            JWKSet jwkSet = new JWKSet(signingKey);
            return (selector, context) -> selector.select(jwkSet);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to load persistent Identity RSA signing keys", exception);
        }
    }

    @Bean
    JwtDecoder jwtDecoder(JWKSource<SecurityContext> jwkSource) {
        return OAuth2AuthorizationServerConfiguration.jwtDecoder(jwkSource);
    }

    @Bean
    AuthorizationServerSettings authorizationServerSettings(
            @Value("${identity.security.issuer}") String issuer) {
        return AuthorizationServerSettings.builder().issuer(issuer).build();
    }

    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> identityJwtCustomizer(JdbcTemplate jdbcTemplate) {
        return context -> {
            if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(context.getAuthorizationGrantType())) {
                return;
            }
            String username = context.getPrincipal().getName();
            List<String> roles = jdbcTemplate.query("""
                    SELECT r.role_code FROM identity_user u
                    JOIN identity_user_role ur ON ur.user_id = u.user_id
                    JOIN identity_role r ON r.role_id = ur.role_id
                    WHERE u.username = ? AND r.enabled = TRUE
                    """, (rs, row) -> rs.getString(1), username);
            List<String> permissions = jdbcTemplate.query("""
                    SELECT DISTINCT p.permission_code FROM identity_user u
                    JOIN identity_user_role ur ON ur.user_id = u.user_id
                    JOIN identity_role r ON r.role_id = ur.role_id
                    JOIN identity_role_permission rp ON rp.role_id = r.role_id
                    JOIN identity_permission p ON p.permission_id = rp.permission_id
                    WHERE u.username = ? AND r.enabled = TRUE AND p.enabled = TRUE
                    """, (rs, row) -> rs.getString(1), username);
            context.getClaims().claim("roles", roles).claim("permissions", permissions);
        };
    }

    @Bean
    @Order(1)
    SecurityFilterChain authorizationServerChain(
            HttpSecurity http, RegisteredClientRepository clients,
            OAuth2AuthorizationService authorizations,
            OAuth2AuthorizationConsentService consents,
            AuthorizationServerSettings settings) throws Exception {
        OAuth2AuthorizationServerConfigurer authorizationServer =
                OAuth2AuthorizationServerConfigurer.authorizationServer();
        http.securityMatcher(authorizationServer.getEndpointsMatcher())
                .with(authorizationServer, server -> server
                        .registeredClientRepository(clients)
                        .authorizationService(authorizations)
                        .authorizationConsentService(consents)
                        .authorizationServerSettings(settings)
                        .oidc(Customizer.withDefaults()))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
                        new LoginUrlAuthenticationEntryPoint("/login"),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain identityApiChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/api/v1/identity/**")
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .oauth2ResourceServer(resource -> resource.jwt(Customizer.withDefaults()));
        return http.build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain loginChain(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .anyRequest().authenticated())
                .formLogin(Customizer.withDefaults());
        return http.build();
    }

    @Bean
    RegisteredClient identityServiceClient(
            RegisteredClientRepository repository, PasswordEncoder encoder,
            @Value("${identity.security.clients.service.id}") String clientId,
            @Value("${identity.security.clients.service.secret}") String clientSecret) {
        if (clientSecret == null || clientSecret.isBlank()) {
            throw new IllegalStateException("IDENTITY_SERVICE_CLIENT_SECRET must be provided through a Secret");
        }
        RegisteredClient existing = repository.findByClientId(clientId);
        if (existing != null) return existing;
        RegisteredClient client = RegisteredClient.withId(java.util.UUID.randomUUID().toString())
                .clientId(clientId).clientSecret(encoder.encode(clientSecret))
                .clientName("MTX platform service")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("identity.read")
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(java.time.Duration.ofMinutes(10)).build())
                .build();
        repository.save(client);
        return client;
    }

    @Bean
    RegisteredClient identityConsoleClient(
            RegisteredClientRepository repository,
            @Value("${identity.security.clients.console.id}") String clientId,
            @Value("${identity.security.clients.console.redirect-uri}") String redirectUri) {
        RegisteredClient existing = repository.findByClientId(clientId);
        if (existing != null) return existing;
        RegisteredClient client = RegisteredClient.withId(java.util.UUID.randomUUID().toString())
                .clientId(clientId).clientName("MTX Console")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri(redirectUri).scope("openid").scope("profile").scope("identity.read")
                .clientSettings(ClientSettings.builder().requireProofKey(true)
                        .requireAuthorizationConsent(false).build())
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(java.time.Duration.ofMinutes(10))
                        .reuseRefreshTokens(false).build())
                .build();
        repository.save(client);
        return client;
    }
}
