-- =============================================================================
-- P08 建表 SQL：审计日志
-- 依据：docs/02-总体设计.md §6.2.8
-- 执行：mysql -h 127.0.0.1 -u <user> -p <database> < p08_audit.sql
--
-- 约定：
--   · detail 为 JSON，写入前必须已脱敏（禁止密码、Token、验证码）
--   · 不建外键：操作人可能为空（登录失败时还没有 user_id）
--   · 索引：按动作+时间倒序查后台列表；按人查历史；按 trace 反查
-- =============================================================================

CREATE TABLE IF NOT EXISTS `audit_log` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `user_id`       BIGINT UNSIGNED     NULL             COMMENT '操作人；系统动作/登录失败可空 FR-40',
  `action`        VARCHAR(64)     NOT NULL             COMMENT 'LOGIN/LOGIN_FAIL/DOC_UPLOAD/DOC_DELETE/BANNED_WORD_UPSERT',
  `resource_type` VARCHAR(32)         NULL             COMMENT 'DOCUMENT/USER/BANNED_WORD',
  `resource_id`   VARCHAR(64)         NULL             COMMENT '资源标识',
  `detail`        JSON                NULL             COMMENT '附加信息，必须已脱敏 NFR-12',
  `ip`            VARCHAR(45)         NULL             COMMENT '支持 IPv6',
  `user_agent`    VARCHAR(255)        NULL             COMMENT '客户端标识',
  `result`        VARCHAR(16)     NOT NULL             COMMENT 'SUCCESS/FAIL',
  `trace_id`      VARCHAR(64)         NULL             COMMENT '全链路追踪号',
  `created_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_action_created` (`action`, `created_at` DESC),
  KEY `idx_user_created` (`user_id`, `created_at` DESC),
  KEY `idx_trace` (`trace_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='审计日志 FR-40';
