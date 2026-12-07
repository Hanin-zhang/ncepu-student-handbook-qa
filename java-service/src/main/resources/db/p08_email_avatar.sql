-- =============================================================================
-- P08 新库建表：邮箱验证码
-- 适用：全新的库（sys_user 由 p08_auth.sql 创建，已含 email/icon/可空 password_hash）
-- 已有库升级请执行 p08_email_avatar_alter.sql
-- =============================================================================

CREATE TABLE IF NOT EXISTS `email_verification_code` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `email`      VARCHAR(128)    NOT NULL COMMENT '目标邮箱',
  `code_hash`  CHAR(64)        NOT NULL COMMENT 'SHA-256(验证码)，不存明文',
  `purpose`    VARCHAR(16)     NOT NULL DEFAULT 'LOGIN' COMMENT 'LOGIN',
  `attempts`   TINYINT         NOT NULL DEFAULT 0 COMMENT '已尝试验证次数',
  `used`       TINYINT         NOT NULL DEFAULT 0 COMMENT '1 已使用（一次性）',
  `expires_at` DATETIME(3)     NOT NULL COMMENT '过期时间',
  `ip`         VARCHAR(45)         NULL COMMENT '请求方 IP',
  `created_at` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_email_created` (`email`, `created_at` DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='邮箱验证码';
