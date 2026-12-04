package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.DocDocument;

/**
 * {@code doc_document} 的 CRUD（P05 只需 insert / 按 id 更新状态）。
 *
 * <p>删除文档时的状态迁移在 P10 接入；本阶段不提供物理删除——
 * 02 §5.3 要求「向量与原文一起清」，删记录必须和 Python 的删除结果绑定。
 */
public interface DocDocumentMapper extends BaseMapper<DocDocument> {
}
