-- 每个会话一行。ready_at 非空表示待处理，领取时顺延，进程退出后可再次领取。
CREATE TABLE IF NOT EXISTS chat_session_summary (
    session_id BIGINT UNSIGNED NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    through_id BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '摘要已覆盖的最后一条 ASSISTANT 消息',
    summary_text TEXT NOT NULL,
    subject VARCHAR(64) NOT NULL DEFAULT '',
    revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
    ready_at DATETIME(3) NULL,
    PRIMARY KEY (session_id),
    KEY idx_summary_ready (ready_at, session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
