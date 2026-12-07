-- =============================================================================
-- P08 增量 SQL：用户资料（display_name 已存在，这里补 icon）
-- 执行：mysql -h 127.0.0.1 -u <user> -p <database> < p08_profile.sql
-- 说明：
--   · 新建库直接跑 p08_auth.sql 即可（已含 icon 列），本脚本只给已建过表的环境用
--   · MySQL 8 的 ADD COLUMN 不支持 IF NOT EXISTS，重复执行会报 1060（Duplicate column），
--     属预期；升级脚本只应执行一次
-- =============================================================================

ALTER TABLE `sys_user`
  ADD COLUMN `icon` VARCHAR(255) NULL COMMENT '头像 object key（非 URL）；一期只落库，上传后续接 OSS'
  AFTER `display_name`;
