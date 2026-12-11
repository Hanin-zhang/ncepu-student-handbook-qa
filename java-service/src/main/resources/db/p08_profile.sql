-- =============================================================================
-- P08 增量 SQL：用户资料（display_name 已存在，这里补 icon）
-- 执行：mysql -h 127.0.0.1 -u <user> -p <database> < p08_profile.sql
--
-- 说明：新建库直接跑 p08_auth.sql 即可（建表时已含 icon 列），本脚本只给
-- 已建过表的环境用。但 db-migrate.sh 会无差别执行 db/ 下所有脚本，因此本脚本
-- 必须自身幂等，否则新库会在 p08_auth 建表后于此处报 1060。
--
-- 幂等策略：MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS（那是 MariaDB 扩展，
-- 在 mysql:8.0 上会报 1064），因此先查 information_schema，缺列才 ALTER。
-- =============================================================================

SET @has_icon := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'icon'
);
SET @sql := IF(@has_icon = 0,
  'ALTER TABLE `sys_user` ADD COLUMN `icon` VARCHAR(255) NULL COMMENT ''头像 object key（非 URL）；一期只落库，上传后续接 OSS'' AFTER `display_name`',
  'SELECT 1'
);
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
