package com.mtx.dataplatform.identity.security;

import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/**
 * 从 Identity 持久化用户、角色和权限关系中装配 Spring Security 主体。
 * 账号停用由 enabled 字段控制；角色和权限均映射为 Spring Security Authority。
 */
@Service
public class JdbcIdentityUserDetailsService implements UserDetailsService {

    private final JdbcTemplate jdbcTemplate;

    public JdbcIdentityUserDetailsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        List<UserDetails> users = jdbcTemplate.query(
                """
                SELECT user_id, username, password_hash, enabled
                FROM identity_user
                WHERE username = ?
                """,
                (rs, rowNum) -> {
                    String userId = rs.getString("user_id");
                    List<GrantedAuthority> authorities = new ArrayList<>();
                    authorities.addAll(jdbcTemplate.query(
                            """
                            SELECT r.role_code
                            FROM identity_user_role ur
                            JOIN identity_role r ON r.role_id = ur.role_id
                            WHERE ur.user_id = ? AND r.enabled = TRUE
                            """,
                            (roleRs, roleRow) -> new SimpleGrantedAuthority("ROLE_" + roleRs.getString(1)),
                            userId));
                    authorities.addAll(jdbcTemplate.query(
                            """
                            SELECT DISTINCT p.permission_code
                            FROM identity_user_role ur
                            JOIN identity_role r ON r.role_id = ur.role_id
                            JOIN identity_role_permission rp ON rp.role_id = r.role_id
                            JOIN identity_permission p ON p.permission_id = rp.permission_id
                            WHERE ur.user_id = ? AND r.enabled = TRUE AND p.enabled = TRUE
                            """,
                            (permissionRs, permissionRow) ->
                                    new SimpleGrantedAuthority(permissionRs.getString(1)),
                            userId));
                    return User.withUsername(rs.getString("username"))
                            .password(rs.getString("password_hash"))
                            .disabled(!rs.getBoolean("enabled"))
                            .authorities(authorities)
                            .build();
                },
                username);
        if (users.isEmpty()) {
            throw new UsernameNotFoundException("Identity user not found");
        }
        return users.getFirst();
    }
}
