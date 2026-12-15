-- Worker 输出内容的不可变登记。
-- 同一 Claim 身份只保留第一份内容摘要。登记成功不代表 Doris 已写入，也不代表 Dataset 已发布。
CREATE TABLE worker_output_registration (
    output_registration_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fencing_token BIGINT UNSIGNED NOT NULL,
    claim_generation BIGINT UNSIGNED NOT NULL,
    content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    content_size_bytes BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (output_registration_id),
    UNIQUE KEY uq_worker_output_registration_identity (
        task_id, attempt_id, fencing_token, claim_generation
    ),
    CONSTRAINT chk_worker_output_registration_token CHECK (fencing_token > 0),
    CONSTRAINT chk_worker_output_registration_generation CHECK (claim_generation > 0),
    CONSTRAINT chk_worker_output_registration_sha256 CHECK (content_sha256 REGEXP '^[0-9a-f]{64}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
