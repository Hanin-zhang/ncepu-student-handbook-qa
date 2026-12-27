-- 与问答日志采用相同保留策略，逻辑删除会话后管理员仍可核查原回答。
CREATE TABLE IF NOT EXISTS chat_feedback (
  message_id BIGINT UNSIGNED NOT NULL COMMENT '所评 ASSISTANT 消息，每条回答一份反馈',
  user_id BIGINT UNSIGNED NOT NULL COMMENT '由服务端从当前登录身份取得',
  rating VARCHAR(16) NOT NULL COMMENT 'HELPFUL / UNHELPFUL',
  reason VARCHAR(24) NULL COMMENT 'INCORRECT / CITATION / INCOMPLETE / UNRESOLVED / OTHER',
  note VARCHAR(500) NULL COMMENT '学生补充说明',
  version INT UNSIGNED NOT NULL DEFAULT 1 COMMENT '学生修改和管理员处理共用版本',
  handled_by BIGINT UNSIGNED NULL,
  handled_at DATETIME(3) NULL COMMENT '空表示待处理',
  handling_note VARCHAR(500) NULL COMMENT '管理员内部备注',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (message_id),
  KEY idx_feedback_updated (updated_at DESC, message_id DESC),
  KEY idx_feedback_pending (handled_at, updated_at DESC, message_id DESC),
  KEY idx_feedback_rating (rating, updated_at DESC, message_id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='回答反馈';
