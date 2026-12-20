-- P17：在 p09_chat.sql 之后执行。新库和存量库均可重跑，不回填历史消息。
CREATE TABLE IF NOT EXISTS user_daily_quota (
  user_id BIGINT UNSIGNED NOT NULL,
  quota_date DATE NOT NULL COMMENT '提问时所在的业务自然日',
  used_count INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '含已受理的在途提问',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id, quota_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户每日提问次数';

SET @has_quota_date := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'chat_message' AND COLUMN_NAME = 'quota_date'
);
SET @sql := IF(@has_quota_date = 0,
  'ALTER TABLE chat_message ADD COLUMN quota_date DATE NULL COMMENT ''仅已计次的 ASSISTANT 有值，退回后清空''',
  'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
