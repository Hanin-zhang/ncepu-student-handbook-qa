-- =============================================================================
-- P11：会话标题来源（自动生成 / 用户手改）
--
-- 背景：首问后异步生成更短的标题；用户一旦手改，就不再自动覆盖。
-- 执行顺序：p09_chat.sql 之后
--
-- 幂等策略：MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS（那是 MariaDB 扩展，
-- 在 mysql:8.0 上会报 1064），因此先查 information_schema，缺列才 ALTER。
-- 这样重复部署或迁移重跑都不会报 1060。
-- =============================================================================

SET @has_title_source := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'chat_session' AND COLUMN_NAME = 'title_source'
);
SET @sql := IF(@has_title_source = 0,
  'ALTER TABLE `chat_session` ADD COLUMN `title_source` VARCHAR(8) NOT NULL DEFAULT ''AUTO'' COMMENT ''AUTO=自动生成 / USER=用户手改；USER 后不再自动更新标题'' AFTER `title`',
  'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
