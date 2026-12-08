-- =============================================================================
-- P09：会话、消息、引用（严格照 03 §6 DDL；不建外键、不塞种子数据）
--
-- 执行顺序：p05_document.sql → p07_banned_word.sql → p08_*.sql → 本文件
-- =============================================================================

CREATE TABLE IF NOT EXISTS `chat_session` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '会话ID，作为 ChatRequest.session_id 的字符串形态',
  `user_id`    BIGINT UNSIGNED NOT NULL                COMMENT '归属用户 FR-35 FR-37',
  `title`      VARCHAR(128)        NULL                COMMENT '会话标题，取首问截断',
  `model_id`   VARCHAR(64)         NULL                COMMENT '会话级模型选择，内部 id；空=服务端默认',
  `deleted`    TINYINT         NOT NULL DEFAULT 0      COMMENT '逻辑删除',
  `created_at` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近活跃 FR-37',
  PRIMARY KEY (`id`),
  KEY `idx_user_updated` (`user_id`, `deleted`, `updated_at` DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='问答会话 FR-35';

CREATE TABLE IF NOT EXISTS `chat_message` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '消息ID',
  `session_id`     BIGINT UNSIGNED NOT NULL                COMMENT '所属会话 FR-35 FR-36',
  `user_id`        BIGINT UNSIGNED NOT NULL                COMMENT '提问用户 FR-37 FR-39',
  `role`           VARCHAR(16)     NOT NULL                COMMENT 'USER / ASSISTANT',
  `content`        MEDIUMTEXT          NULL                COMMENT '正文；拒答时为统一引导语 FR-36',
  `status`         VARCHAR(16)     NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/OK/REFUSED/ERROR FR-29 FR-39',
  `refusal_reason` VARCHAR(32)         NULL                COMMENT 'OUT_OF_DOMAIN/QUESTION_BANNED/ANSWER_BANNED；NO_CONTEXT 一期不产生',
  `model_id`       VARCHAR(64)         NULL                COMMENT '本条答案实际使用的模型 id（空=服务端默认）',
  `trace_id`       VARCHAR(64)         NULL                COMMENT '请求追踪，与 x-request-id 同值',
  `latency_ms`     INT                 NULL                COMMENT '生成耗时 ms，仅记录不设阈值',
  `created_at`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '时间 FR-39',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_trace_role` (`trace_id`, `role`) COMMENT '幂等：同 trace 同角色仅一条',
  KEY `idx_session_created` (`session_id`, `created_at`),
  KEY `idx_user_created` (`user_id`, `created_at`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='问答消息 FR-36';

CREATE TABLE IF NOT EXISTS `chat_citation` (
  `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `message_id`   BIGINT UNSIGNED NOT NULL             COMMENT '所属答案消息 FR-26',
  `doc_id`       VARCHAR(36)     NOT NULL             COMMENT '来源文档 FR-26',
  `title`        VARCHAR(255)        NULL             COMMENT '文档标题/文件名',
  `section_path` VARCHAR(512)        NULL             COMMENT '章节路径 FR-09 FR-26',
  `clause`       VARCHAR(128)        NULL             COMMENT '条款编号',
  `source`       VARCHAR(255)        NULL             COMMENT '来源说明 FR-09',
  `version`      VARCHAR(32)         NULL             COMMENT '文档版本 FR-09',
  `chunk_index`  INT                 NULL             COMMENT '分块序号 FR-09',
  `score`        DECIMAL(6,4)        NULL             COMMENT '相似度，一期仅记录',
  `rank_no`      INT             NOT NULL             COMMENT '展示顺序 FR-27',
  `snippet`      VARCHAR(512)        NULL             COMMENT '命中摘要',
  `created_at`   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_message_rank` (`message_id`, `rank_no`),
  KEY `idx_doc` (`doc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='引用来源 FR-26';
