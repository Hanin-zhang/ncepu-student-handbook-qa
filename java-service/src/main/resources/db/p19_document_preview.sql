-- DOCX 标准 MIME 需要 71 字符。已扩容的库重复执行时跳过。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
  AND table_name='doc_document' AND column_name='mime_type' AND character_maximum_length < 128),
  'ALTER TABLE doc_document MODIFY COLUMN mime_type VARCHAR(128) NULL COMMENT ''原始文件标准 MIME''', 'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
