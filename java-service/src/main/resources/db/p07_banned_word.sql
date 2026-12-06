-- =============================================================================
-- P07 建表 SQL：违禁词表
--
-- 依据：docs/02-总体设计.md §6.2.9、docs/03-详细设计技术方案.md §6
-- 执行：mysql -h 127.0.0.1 -u <user> -p <database> < p07_banned_word.sql
--
-- 约定：
--   · utf8mb4 / utf8mb4_0900_ai_ci
--   · 不建外键：以应用层保证一致性（03 §6「索引设计说明」末条）
--   · 唯一键是 (word, scope)：同一个词可以在 QUESTION / ANSWER 两个 scope 下
--     分别存在并各自启停（02 §6.2.9）
--   · 不塞种子数据：词条由管理后台 R-16 创建，避免演示数据污染真实词表
-- =============================================================================

CREATE TABLE IF NOT EXISTS `banned_word` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `word`       VARCHAR(128)    NOT NULL             COMMENT '词条 FR-31 FR-33',
  `scope`      VARCHAR(16)     NOT NULL DEFAULT 'BOTH' COMMENT 'QUESTION/ANSWER/BOTH FR-31',
  `match_type` VARCHAR(16)     NOT NULL DEFAULT 'CONTAINS' COMMENT '一期只支持 CONTAINS',
  `enabled`    TINYINT         NOT NULL DEFAULT 1   COMMENT '是否启用 FR-33',
  `created_by` BIGINT UNSIGNED     NULL             COMMENT '创建管理员 FR-40',
  `created_at` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_word_scope` (`word`, `scope`),
  KEY `idx_enabled` (`enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='违禁词表 FR-33';
