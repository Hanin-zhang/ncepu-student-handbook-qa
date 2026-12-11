-- =============================================================================
-- P08 存量库升级：email 列 + 可空密码（验证码表见 p08_email_avatar.sql）
--
-- 幂等策略：MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS（那是 MariaDB 扩展，
-- 在 mysql:8.0 上会报 1064），因此先查 information_schema，缺什么才 ALTER 什么。
-- 与 db-migrate.sh 的 schema_migration 表登记构成双保险：即使脚本被重复执行、
-- 或上次执行到一半失败（列加了但没登记），也不会报 1060/1061。
-- =============================================================================

-- 1) email 列：缺了才加
SET @has_email := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'email'
);
SET @sql := IF(@has_email = 0,
  'ALTER TABLE `sys_user` ADD COLUMN `email` VARCHAR(128) NULL COMMENT ''邮箱；验证码登录唯一键'' AFTER `username`',
  'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2) uk_email 唯一索引：缺了才加
SET @has_uk_email := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND INDEX_NAME = 'uk_email'
);
SET @sql := IF(@has_uk_email = 0,
  'ALTER TABLE `sys_user` ADD UNIQUE KEY `uk_email` (`email`)',
  'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3) password_hash 改可空：MODIFY COLUMN 本身幂等，重复执行不报错
ALTER TABLE `sys_user`
  MODIFY COLUMN `password_hash` VARCHAR(100) NULL COMMENT 'BCrypt 哈希；邮箱登录用户为 NULL';
