-- =============================================================================
-- P08 用户认证与权限管理
-- 根据 docs/03-详细设计技术方案.md
-- =============================================================================

SET NAMES utf8mb4;

-- 01. 用户表
CREATE TABLE IF NOT EXISTS `sys_user` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `username` VARCHAR(64) NOT NULL COMMENT '登录名 FR-01；邮箱用户取邮箱',
  `email` VARCHAR(128) NULL COMMENT '邮箱；验证码登录唯一键',
  `password_hash` VARCHAR(100) NULL COMMENT 'BCrypt 哈希；邮箱登录用户为 NULL',
  `display_name` VARCHAR(64) NULL COMMENT '展示名，默认等于 username',
  `icon` VARCHAR(255) NULL COMMENT '头像 object key（非 URL）；一期只落库，上传后续接 OSS',
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1 启用 0 禁用',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `updated_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  `last_login_at` DATETIME(3) NULL COMMENT '最近登录 FR-40',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`),
  UNIQUE KEY `uk_email` (`email`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci COMMENT='用户 FR-01';

-- 02. 角色表
CREATE TABLE IF NOT EXISTS `sys_role` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code` VARCHAR(32) NOT NULL COMMENT 'STUDENT/ADMIN/REVIEWER FR-02',
  `name` VARCHAR(64) NOT NULL COMMENT '角色名',
  `description` VARCHAR(255) NULL COMMENT '描述',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci COMMENT='角色 FR-02';

-- 03. 用户角色关联表
CREATE TABLE IF NOT EXISTS `sys_user_role` (
  `user_id` BIGINT UNSIGNED NOT NULL COMMENT '用户 FR-02',
  `role_id` BIGINT UNSIGNED NOT NULL COMMENT '角色 FR-02',
  PRIMARY KEY (`user_id`, `role_id`),
  KEY `idx_role` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci COMMENT='用户角色关联 FR-02';

-- 04. 初始化角色（重复执行不会重复插入）
INSERT IGNORE INTO `sys_role` (`code`, `name`, `description`)
VALUES
  ('STUDENT', '学生', '普通学生用户'),
  ('ADMIN', '管理员', '系统管理员'),
  ('REVIEWER', '审核员', '文档审核人员');
