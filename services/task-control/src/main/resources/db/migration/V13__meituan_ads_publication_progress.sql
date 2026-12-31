-- 美团订单日订单量指标（ADS）自动发布进度。
--
-- 为什么需要独立表：ODS 进度挂在 task_ingestion_event_inbox、DWD 进度挂在
-- task_publication_committed_inbox，两者都以「平台自动创建任务」为前提；
-- DIM 与 DWS 已各自拥有独立进度表。ADS 任务当前仍由人工 POST /internal/tasks
-- 创建（DWS Publication COMMITTED 尚未自动创建 ADS Task），没有对应 Inbox 行，
-- 因此需要一张独立进度表承载 ADS 发布语义，不复用 ODS / DWD / DIM / DWS 的字段含义。
--
-- 幂等身份是 (dataset_id, task_id, attempt_id)：同一 Task 的同一 Attempt 只会有一行，
-- 重复扫描、任务重放与多实例并发都收敛到同一行，不会产生第二条 Publication。
CREATE TABLE task_ads_publication_progress (
    progress_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT
        COMMENT '自增主键；仅用于存储层定位，不参与业务幂等判断',
    dataset_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '目标数据集标识（dataset.example.ads-meituan-order-daily-metric）；参与幂等唯一键',
    task_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'Task Control 的 ADS 任务标识；参与幂等唯一键',
    attempt_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT '该任务被接受执行结果的 Attempt 标识；参与幂等唯一键',
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'OPEN'
        COMMENT 'ADS 自动发布进度：OPEN=待自动发布，COMPLETED=已确认发布完成（含幂等命中已发布意图）',
    attempts INT UNSIGNED NOT NULL DEFAULT 0
        COMMENT 'ADS 自动发布失败次数；用于扫描排序，避免单条失败长期占满批次',
    next_attempt_at DATETIME(6) NULL
        COMMENT 'ADS 自动发布下次可尝试时间（UTC）；NULL 表示立即可尝试，用于失败退避',
    created_at DATETIME(6) NOT NULL
        COMMENT '进度行创建时间（UTC），即首次发现该执行身份的时刻',
    updated_at DATETIME(6) NOT NULL
        COMMENT '进度行最后更新时间（UTC）；状态或退避变化时刷新',
    PRIMARY KEY (progress_id),
    UNIQUE KEY uq_task_ads_publication_identity (dataset_id, task_id, attempt_id),
    KEY idx_task_ads_publication_scan (status, attempts, next_attempt_at),
    KEY idx_task_ads_publication_task (task_id),
    CONSTRAINT chk_task_ads_publication_status CHECK (status IN ('OPEN', 'COMPLETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
    COMMENT = '美团订单日订单量指标（ADS）自动发布进度；Task Control 只记录是否已确认发布完成，不跨库 JOIN Platform Management';
