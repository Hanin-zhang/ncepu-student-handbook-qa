-- 每次成功导入保存不可变的官网快照来源。旧版保留历史引用，只有当前版参与检索。
CREATE TABLE IF NOT EXISTS doc_web_source (
    doc_id VARCHAR(36) NOT NULL,
    original_url VARCHAR(2048) NOT NULL,
    canonical_url VARCHAR(2048) NOT NULL,
    url_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    content_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    publisher VARCHAR(128) NOT NULL,
    published_at DATE NULL,
    fetched_at DATETIME(3) NOT NULL,
    parser_type VARCHAR(24) NOT NULL,
    revision INT UNSIGNED NOT NULL,
    active TINYINT(1) NOT NULL DEFAULT 1,
    current_url CHAR(64) CHARACTER SET ascii GENERATED ALWAYS AS (IF(active=1,url_hash,NULL)) STORED,
    PRIMARY KEY (doc_id),
    UNIQUE KEY uk_web_active (current_url),
    UNIQUE KEY uk_web_revision (url_hash,revision),
    KEY idx_web_content (content_hash,active),
    KEY idx_web_active (active,doc_id),
    CONSTRAINT fk_web_doc FOREIGN KEY (doc_id) REFERENCES doc_document(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
