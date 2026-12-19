-- Identity 最小持久化模型：用户、角色、权限及其关联。
-- 认证协议和令牌授权记录由后续 OAuth2 Authorization Server 切片引入；
-- 本迁移不创建默认管理员，也不写入任何明文或默认凭据。

CREATE TABLE identity_user (
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    username VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL,
    password_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    email VARCHAR(254) NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (user_id),
    UNIQUE KEY uq_identity_user_username (username),
    UNIQUE KEY uq_identity_user_email (email),
    KEY idx_identity_user_enabled (enabled, username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE identity_role (
    role_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    role_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    role_name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (role_id),
    UNIQUE KEY uq_identity_role_code (role_code),
    KEY idx_identity_role_enabled (enabled, role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE identity_permission (
    permission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    permission_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    permission_name VARCHAR(128) NOT NULL,
    description VARCHAR(512) NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (permission_id),
    UNIQUE KEY uq_identity_permission_code (permission_code),
    KEY idx_identity_permission_enabled (enabled, permission_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE identity_user_role (
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    role_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (user_id, role_id),
    KEY idx_identity_user_role_role (role_id, user_id),
    CONSTRAINT fk_identity_user_role_user FOREIGN KEY (user_id)
        REFERENCES identity_user (user_id) ON DELETE RESTRICT,
    CONSTRAINT fk_identity_user_role_role FOREIGN KEY (role_id)
        REFERENCES identity_role (role_id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE identity_role_permission (
    role_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    permission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (role_id, permission_id),
    KEY idx_identity_role_permission_permission (permission_id, role_id),
    CONSTRAINT fk_identity_role_permission_role FOREIGN KEY (role_id)
        REFERENCES identity_role (role_id) ON DELETE RESTRICT,
    CONSTRAINT fk_identity_role_permission_permission FOREIGN KEY (permission_id)
        REFERENCES identity_permission (permission_id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
