-- =============================================================================
-- P08 存量库升级：email 列 + 可空密码（验证码表见 p08_email_avatar.sql）
-- 只执行一次；重复执行会报 1060（Duplicate column）/ 1061（Duplicate key），属预期
-- =============================================================================

ALTER TABLE `sys_user`
  ADD COLUMN `email` VARCHAR(128) NULL COMMENT '邮箱；验证码登录唯一键' AFTER `username`,
  ADD UNIQUE KEY `uk_email` (`email`);

ALTER TABLE `sys_user`
  MODIFY COLUMN `password_hash` VARCHAR(100) NULL COMMENT 'BCrypt 哈希；邮箱登录用户为 NULL';
