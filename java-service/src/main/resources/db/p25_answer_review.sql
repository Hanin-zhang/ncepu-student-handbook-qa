-- 存量消息按直发处理，模式在受理时固定。草稿与正式内容、引用物理分离。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
    AND table_name='chat_message' AND column_name='review_mode'),
    'SELECT 1',
    'ALTER TABLE chat_message ADD COLUMN review_mode TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT ''0 直发，1 人工审核''');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS chat_review (
    message_id BIGINT UNSIGNED NOT NULL,
    draft_content MEDIUMTEXT NOT NULL,
    citations_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'WAITING',
    version INT UNSIGNED NOT NULL DEFAULT 1,
    reviewer_id BIGINT UNSIGNED NULL,
    review_reason VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reviewed_at DATETIME(3) NULL,
    PRIMARY KEY (message_id),
    KEY idx_review_status_time (status,created_at,message_id),
    KEY idx_review_time (reviewed_at),
    CONSTRAINT fk_review_message FOREIGN KEY (message_id) REFERENCES chat_message(id),
    CONSTRAINT chk_review_status CHECK (status IN ('WAITING','APPROVED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人工审核草稿、引用定位及操作记录';
