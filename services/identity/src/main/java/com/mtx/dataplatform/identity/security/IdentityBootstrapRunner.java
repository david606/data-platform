package com.mtx.dataplatform.identity.security;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 首次启动时以部署 Secret 初始化最低限度的管理员主体。
 * 只在账号不存在时创建；已存在账号的密码和状态绝不被启动流程覆盖。
 */
@Component
@ConditionalOnProperty(prefix = "identity.security", name = "enabled", havingValue = "true", matchIfMissing = true)
public class IdentityBootstrapRunner implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final String username;
    private final String password;

    public IdentityBootstrapRunner(
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder,
            @Value("${identity.security.bootstrap.admin.username}") String username,
            @Value("${identity.security.bootstrap.admin.password}") String password) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.username = username;
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (username == null || username.isBlank() || password == null || password.length() < 16) {
            throw new IllegalStateException(
                    "Identity bootstrap admin username and a 16+ character password must be provided by Secret");
        }
        String roleId = ensureRole();
        ensurePermission(roleId, "identity.read", "Read identity profile");
        if (jdbc.queryForObject(
                "SELECT COUNT(*) FROM identity_user WHERE username = ?", Integer.class, username) == 0) {
            String userId = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO identity_user
                        (user_id, username, password_hash, display_name, enabled, created_at, updated_at)
                    VALUES (?, ?, ?, ?, TRUE, NOW(6), NOW(6))
                    """, userId, username, passwordEncoder.encode(password), "Platform Administrator");
            jdbc.update("""
                    INSERT INTO identity_user_role (user_id, role_id, created_at)
                    VALUES (?, ?, NOW(6))
                    """, userId, roleId);
        }
    }

    private String ensureRole() {
        String existing = jdbc.query(
                "SELECT role_id FROM identity_role WHERE role_code = 'PLATFORM_ADMIN'",
                rs -> rs.next() ? rs.getString(1) : null);
        if (existing != null) {
            return existing;
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO identity_role
                    (role_id, role_code, role_name, enabled, created_at, updated_at)
                VALUES (?, 'PLATFORM_ADMIN', 'Platform Administrator', TRUE, NOW(6), NOW(6))
                """, id);
        return id;
    }

    private void ensurePermission(String roleId, String code, String name) {
        String permissionId = jdbc.query(
                "SELECT permission_id FROM identity_permission WHERE permission_code = ?",
                rs -> rs.next() ? rs.getString(1) : null, code);
        if (permissionId == null) {
            permissionId = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO identity_permission
                        (permission_id, permission_code, permission_name, enabled, created_at, updated_at)
                    VALUES (?, ?, ?, TRUE, NOW(6), NOW(6))
                    """, permissionId, code, name);
        }
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM identity_role_permission
                WHERE role_id = ? AND permission_id = ?
                """, Integer.class, roleId, permissionId);
        if (count == null || count == 0) {
            jdbc.update("""
                    INSERT INTO identity_role_permission (role_id, permission_id, created_at)
                    VALUES (?, ?, NOW(6))
                    """, roleId, permissionId);
        }
    }
}
