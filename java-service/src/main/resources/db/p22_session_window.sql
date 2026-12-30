-- 单机性能优化。逐项判断以支持部分成功后重新执行。

SET @ddl = IF(EXISTS(
  SELECT 1 FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'chat_session' AND column_name = 'pinned_at'
), 'SELECT 1', 'ALTER TABLE chat_session ADD COLUMN pinned_at DATETIME(3) NULL DEFAULT NULL');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS(
  SELECT 1 FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'chat_session' AND index_name = 'idx_session_window'
), 'SELECT 1', 'ALTER TABLE chat_session ADD INDEX idx_session_window (user_id, deleted, pinned_at, updated_at DESC, id DESC)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS(
  SELECT 1 FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'chat_session' AND index_name = 'idx_session_pins'
), 'SELECT 1', 'ALTER TABLE chat_session ADD INDEX idx_session_pins (user_id, deleted, pinned_at DESC, id DESC)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS(
  SELECT 1 FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'chat_message' AND index_name = 'idx_turn_history'
), 'SELECT 1', 'ALTER TABLE chat_message ADD INDEX idx_turn_history (session_id, user_id, role, status, id DESC)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
