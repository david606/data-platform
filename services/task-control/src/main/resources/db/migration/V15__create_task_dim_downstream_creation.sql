-- Publication COMMITTED → DWD→DIM 任务自动创建的独立幂等账本。
--
-- 为什么不复用 task_publication_downstream_creation（DWS→ADS 的账本）：
-- 那张表的唯一身份是 (downstream_task_type, upstream_publication_id)，即「一个 Publication
-- 换一个下游任务」。DIM 的幂等语义不同：一条 ODS 物理行只能产生一条维度行，
-- 而同一个 ods_row_ref 可以被多次 DWD 发布引用（重跑、补数、多次来源观测），
-- 若沿用 Publication 身份就会为同一条 ODS 行重复创建 DIM 任务，写出重复维度行。
-- 因此本账本的唯一身份是 (downstream_task_type, ods_row_ref)，
-- upstream_publication_id 只保留用于审计与追踪，不参与幂等判定。
--
-- 为什么不复用 task_publication_committed_inbox（ODS→DWD 的账本）：
-- 那张表同样以 publication_id 为唯一键，且缺少 DIM 所需的 ods_row_ref 去重约束；
-- 在其上追加约束会让一条已验收链路的幂等含义随新链路漂移。
CREATE TABLE task_dim_downstream_creation (
    ledger_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT
        COMMENT '自增主键；仅用于存储层定位，不参与业务幂等判断',
    downstream_task_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '下游任务类型（固定 MEITUAN_ORDER_STATUS_DIM_TRANSFORM）；与 ods_row_ref 共同构成幂等唯一键',
    ods_row_ref VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'DIM 输入所锚定的 ODS 物理行引用（ods-row://表/taskId/attemptId/fencingToken/claimGeneration）；与任务类型共同构成幂等唯一键，保证同一条 ODS 行只建一个 DIM 任务',
    input_manifest_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游 DWD 发布登记的输入摘要，直接取自事件；作为该 ODS 行引用的版本钉，原样下传给 DIM 任务，不重新推导',
    upstream_publication_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '触发本次建任务的上游 DWD Publication 标识；仅用于审计与追踪，不参与幂等判定',
    upstream_dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游数据集标识（固定 dataset.example.dwd-meituan-order）；仅诊断用',
    upstream_dataset_version_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '上游已发布版本标识；仅诊断用，不参与幂等',
    event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '首次处理该 ODS 行引用的事件标识；重复投递时用于识别载荷冲突',
    message_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '首次处理时的消息字节摘要；同一 eventId 出现不同字节即判定载荷冲突',
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '已创建的 DIM 任务标识；仅 TASK_CREATED 终态允许非空',
    disposition VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PROCESSING'
        COMMENT '建任务进度：PROCESSING=事务进行中（非终态，不得 ACK），TASK_CREATED=任务已创建（终态）',
    received_at DATETIME(6) NOT NULL
        COMMENT '账本行创建时间（UTC），即首次处理该 ODS 行引用的时刻',
    processed_at DATETIME(6) NULL
        COMMENT '账本进入终态的时间（UTC）；非终态必须为 NULL',
    PRIMARY KEY (ledger_id),
    UNIQUE KEY uq_task_dim_downstream_identity (downstream_task_type, ods_row_ref),
    UNIQUE KEY uq_task_dim_downstream_event (event_id),
    KEY idx_task_dim_downstream_task (task_id),
    KEY idx_task_dim_downstream_publication (upstream_publication_id),
    CONSTRAINT chk_task_dim_downstream_disposition
        CHECK (disposition IN ('PROCESSING', 'TASK_CREATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT = 'Publication COMMITTED → DWD→DIM 任务自动创建的幂等账本；唯一身份 (task_type, ods_row_ref) 与 ODS→DWD、DWS→ADS 两张账本隔离';
