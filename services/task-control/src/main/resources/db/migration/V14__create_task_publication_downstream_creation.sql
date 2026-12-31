-- Publication COMMITTED → 下游任务自动创建的幂等账本。
--
-- 为什么不复用 task_publication_committed_inbox：
-- 那张表是 ODS → DWD 专用账本，它把「ODS 行引用」写进了必填列
-- （ods_row_ref 非空且带 ods_meituan_order 表名校验），唯一键是 publication_id。
-- 若把它扩展成「所有下游任务通用账本」，就必须让 ods_row_ref 变成可空的多义列、
-- 并为每种下游输入形态增加分支 —— 那会让一条已验收链路的幂等语义随新链路漂移。
-- 因此本功能使用独立账本，职责单一：记录「某个上游 Publication 是否已为某个下游任务类型建过任务」。
--
-- 幂等身份是 (downstream_task_type, upstream_publication_id)，与任务要求一致：
-- 同一 DWS Publication 只允许创建一个 MEITUAN_ORDER_ADS_DAILY_METRIC 任务，
-- 不按日期去重（同一天可以有多次 DWS Publication，各自创建各自的 ADS 任务）。
CREATE TABLE task_publication_downstream_creation (
    ledger_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT
        COMMENT '自增主键；仅用于存储层定位，不参与业务幂等判断',
    downstream_task_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '下游任务类型（如 MEITUAN_ORDER_ADS_DAILY_METRIC）；参与幂等唯一键',
    upstream_publication_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游 Publication 标识，等于事件 payload.publicationId；参与幂等唯一键',
    upstream_dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游数据集标识（如 dataset.example.dws-meituan-order-status-daily）；仅诊断用',
    upstream_dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游已发布版本标识；仅诊断用，不参与幂等',
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '首次处理该 Publication 的事件标识；重复投递时用于识别载荷冲突',
    message_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '首次处理时的消息字节摘要；同一 eventId 出现不同字节即判定载荷冲突',
    input_manifest_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游 Publication 固定的输入引用（dws-window://日期），直接取自事件，不重新推导',
    input_manifest_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游 Publication 固定的输入摘要，直接取自事件；必须等于该窗口描述的 SHA-256',
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '已创建的下游任务标识；仅 TASK_CREATED 终态允许非空',
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PROCESSING'
        COMMENT '建任务进度：PROCESSING=事务进行中（非终态，不得 ACK），TASK_CREATED=任务已创建（终态）',
    received_at DATETIME(6) NOT NULL
        COMMENT '账本行创建时间（UTC），即首次处理该 Publication 的时刻',
    processed_at DATETIME(6) NULL
        COMMENT '账本进入终态的时间（UTC）；非终态必须为 NULL',
    PRIMARY KEY (ledger_id),
    UNIQUE KEY uq_task_publication_downstream_identity (downstream_task_type, upstream_publication_id),
    UNIQUE KEY uq_task_publication_downstream_event (event_id),
    KEY idx_task_publication_downstream_task (task_id),
    CONSTRAINT chk_task_publication_downstream_disposition
        CHECK (disposition IN ('PROCESSING', 'TASK_CREATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT = 'Publication COMMITTED → 下游任务自动创建的幂等账本；与 ODS→DWD 的 inbox 职责隔离';
