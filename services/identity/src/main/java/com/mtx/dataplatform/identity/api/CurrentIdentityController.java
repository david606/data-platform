package com.mtx.dataplatform.identity.api;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 返回当前 Bearer Token 对应的身份主体与授权快照。 */
@RestController
@RequestMapping("/api/v1/identity")
public class CurrentIdentityController {

    private final JdbcTemplate jdbc;

    public CurrentIdentityController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/me")
    public Map<String, Object> current(@AuthenticationPrincipal Jwt jwt) {
        // Client Credentials 主体是 OAuth2 客户端，不对应 identity_user 中的交互用户。
        String clientId = jwt.getClaimAsString("client_id");
        if (clientId != null) {
            return Map.of("principalType", "CLIENT", "clientId", clientId,
                    "roles", List.of(), "permissions", List.of());
        }

        String username = jwt.getSubject();
        List<Map<String, Object>> users = jdbc.queryForList("""
                SELECT user_id, username, display_name, email, enabled
                FROM identity_user WHERE username = ?
                """, username);
        if (users.isEmpty() || !Boolean.TRUE.equals(users.getFirst().get("enabled"))) {
            throw new org.springframework.security.authentication.BadCredentialsException(
                    "Identity principal is unavailable");
        }
        return Map.of(
                "principalType", "USER",
                "user", users.getFirst(),
                "roles", jwt.getClaimAsStringList("roles") == null ? List.of() : jwt.getClaimAsStringList("roles"),
                "permissions", jwt.getClaimAsStringList("permissions") == null
                        ? List.of() : jwt.getClaimAsStringList("permissions"));
    }
}
