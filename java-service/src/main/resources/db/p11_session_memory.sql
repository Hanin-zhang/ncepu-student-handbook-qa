-- 会话级长期记忆默认关闭。先创建 chat_session，再运行本迁移。
SET @has_memory_enabled := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'chat_session' AND COLUMN_NAME = 'memory_enabled'
);
SET @sql := IF(@has_memory_enabled = 0,
  'ALTER TABLE chat_session ADD COLUMN memory_enabled TINYINT(1) NOT NULL DEFAULT 0',
  'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
