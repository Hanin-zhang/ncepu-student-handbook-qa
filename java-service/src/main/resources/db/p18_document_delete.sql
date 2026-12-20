-- 在 p05_document.sql 后执行。保留文档行，按主键更新，超时任务按状态和更新时间扫描。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='doc_document' AND column_name='delete_attempt_id'),
  'SELECT 1', 'ALTER TABLE doc_document ADD COLUMN delete_attempt_id VARCHAR(36) NULL COMMENT ''最近一次删除操作 ID''');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='doc_document' AND column_name='deleted_by'),
  'SELECT 1', 'ALTER TABLE doc_document ADD COLUMN deleted_by BIGINT UNSIGNED NULL COMMENT ''最近发起删除的管理员''');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='doc_document' AND column_name='deleted_at'),
  'SELECT 1', 'ALTER TABLE doc_document ADD COLUMN deleted_at DATETIME(3) NULL COMMENT ''删除完成时间''');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
  AND table_name='doc_document' AND index_name='idx_status_updated'),
  'SELECT 1', 'ALTER TABLE doc_document ADD INDEX idx_status_updated (status, updated_at)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
