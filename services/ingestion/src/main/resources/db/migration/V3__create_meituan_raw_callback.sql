-- 美团回调原始证据表。
--
-- 为什么必须独立成表：ingestion_record.raw_payload 保存的是「转换后的 JSON」，
-- 不是美团回调的原始 form 字节。验签、字段解码、失败复盘都需要可回溯的原始字节，
-- 因此适配器必须自己留存一份原始请求。
--
-- 约束：sig 的值不单独建列、不写日志；只在 form_params_json 中置空，
-- 验签结论只用 signature_status 表达。raw_body 是唯一权威原始证据。
CREATE TABLE ingestion_source_raw_callback (
    raw_callback_id     CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 适配器识别出的平台来源标识，例如 meituan-waimai-order / meituan-waimai-refund
    source_id           VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- app_id + app_poi_code 组合；解析完成前为 NULL
    source_instance_id  VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    -- 回调路径上的通知类型，例如 441 / 440 / 855 / 969 / 205
    notify_type         VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 业务自然键：订单类为 order_id，退款类为 refund_id。用于「按订单查询原始报文」。
    business_key        VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    -- 参与验签的请求 URL（来自服务端配置，不信任客户端 Host 头）
    request_uri         VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    content_type        VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 原始 form 字节，不重编码
    raw_body            LONGBLOB NOT NULL,
    body_sha256         CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 解析后的 form 参数（sig 置空）
    form_params_json    LONGTEXT NULL,
    signature_status    VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    parse_status        VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    -- 成功进入平台 Ingestion 后回填
    ingestion_id        CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    failure_code        VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    received_at         DATETIME(6) NOT NULL,
    PRIMARY KEY (raw_callback_id),
    KEY idx_raw_callback_source (source_id, notify_type, received_at),
    KEY idx_raw_callback_business (business_key, notify_type, received_at),
    CONSTRAINT chk_raw_callback_signature_status
        CHECK (signature_status IN ('VERIFIED', 'REJECTED', 'SKIPPED')),
    CONSTRAINT chk_raw_callback_parse_status
        CHECK (parse_status IN ('RECEIVED', 'PARSED', 'PARSE_FAILED', 'INGESTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
