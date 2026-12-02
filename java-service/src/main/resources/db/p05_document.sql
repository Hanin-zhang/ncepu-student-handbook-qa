-- =============================================================================
-- P05 建表 SQL：文档元数据 + 分块清单
--
-- 依据：docs/03-详细设计技术方案.md §6（DDL 草案）、docs/02-总体设计.md §6.2.6 / §6.2.7
-- 执行：mysql -h 127.0.0.1 -u <user> -p <database> < p05_document.sql
--
-- 约定：
--   · utf8mb4 / utf8mb4_0900_ai_ci（手册含中文与特殊符号）
--   · DATETIME(3)，应用层统一按 UTC 写入
--   · 不建外键：以应用层保证一致性（03 §6「索引设计说明」末条）
--   · 本文件只包含 P05 需要的两张表；用户/角色/会话等表由 P08/P09 交付
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 06. 文档元数据（02 §6.2.6）
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `doc_document` (
  `id`            VARCHAR(36)     NOT NULL             COMMENT 'UUID 即 document_id FR-06 FR-11',
  `file_name`     VARCHAR(255)    NOT NULL             COMMENT '原始文件名 FR-10',
  `title`         VARCHAR(255)        NULL             COMMENT '文档标题 FR-09',
  `version`       VARCHAR(32)     NOT NULL DEFAULT 'v1' COMMENT '版本 语义见 Q-12',
  `source`        VARCHAR(255)        NULL             COMMENT '来源说明 FR-09',
  `permission`    VARCHAR(32)     NOT NULL DEFAULT 'ALL' COMMENT '一期仅占位不参与过滤 UD-07',
  `mime_type`     VARCHAR(64)         NULL             COMMENT 'text/markdown 或 text/plain',
  `size_bytes`    BIGINT UNSIGNED NOT NULL DEFAULT 0   COMMENT '字节数 FR-07',
  `sha256`        CHAR(64)            NULL             COMMENT '整文件摘要 FR-07',
  `status`        VARCHAR(24)     NOT NULL DEFAULT 'PENDING'
                  COMMENT 'PENDING/UPLOADING/PROCESSING/SUCCESS/FAILED/DELETING/DELETED/UNSUPPORTED FR-10',
  `error_message` VARCHAR(512)        NULL             COMMENT '失败原因 FR-10',
  `chunk_count`   INT                 NULL             COMMENT '分块数 FR-15',
  `uploader_id`   BIGINT UNSIGNED NOT NULL             COMMENT '上传管理员 FR-40',
  `created_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '上传时间 FR-10',
  `updated_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_status_created` (`status`, `created_at` DESC),
  KEY `idx_uploader` (`uploader_id`),
  KEY `idx_sha256` (`sha256`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='文档元数据 FR-10';

-- -----------------------------------------------------------------------------
-- 07. 分块清单表（02 §6.2.7；数据源 = IngestResult.chunks）
--
-- 一致性约束：行数 == chunk_count == Qdrant 中该 doc_id 的点数（由 P05 用例锁住）。
-- 只存定位信息，不存正文；正文在 Qdrant payload 的 text 字段。
-- -----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `doc_chunk_meta` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `doc_id`          VARCHAR(36)     NOT NULL         COMMENT '所属文档 FR-09',
  `chunk_index`     INT             NOT NULL         COMMENT '块序号 FR-15',
  `section_path`    VARCHAR(512)        NULL         COMMENT '章节路径 FR-09',
  `clause`          VARCHAR(128)        NULL         COMMENT '条款编号 见00号§6.4 D-04',
  `qdrant_point_id` VARCHAR(64)         NULL         COMMENT '向量点ID',
  `token_count`     INT                 NULL         COMMENT 'Token 数 FR-15',
  `created_at`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_doc_chunk` (`doc_id`, `chunk_index`),
  KEY `idx_doc` (`doc_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='分块清单：Python 经 IngestResult.chunks 回传，Java 批量写入';
