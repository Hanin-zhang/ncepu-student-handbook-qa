package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.DocumentChunkView;
import com.ncepu.rag.dto.DocumentDetailView;
import com.ncepu.rag.dto.DocumentView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.entity.DocChunkMeta;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.entity.DocumentStatus;
import com.ncepu.rag.mapper.DocChunkMetaMapper;
import com.ncepu.rag.mapper.DocDocumentMapper;
import com.ncepu.rag.mapper.WebSourceMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 管理端文档查询（P10：R-11 列表 / R-12 详情+分块预览）。
 *
 * <p>与 {@link DocumentService} 分开是刻意的：上传/入库是一条有状态、有事务边界的链路，
 * 而这里只有只读查询，混在一起会让上传流程更难读。
 *
 * <p>默认隐藏已删除文档，显式按 DELETED 筛选时保留只读记录。
 */
@Service
public class DocumentQueryService {

    /**
     * 列表排序：已入库 → 格式不支持 → 入库失败 → 其他状态；同组按创建时间、id 倒序。
     *
     * <p>分页在数据库侧执行，排序必须写进 SQL，否则只能排当前页而不是全局。
     * 其余状态（处理中/删除相关等）统一放在三类之后，组内仍按时间倒序。
     */
    private static final String LIST_ORDER_SQL =
            "ORDER BY CASE status"
                    + " WHEN 'SUCCESS' THEN 0"
                    + " WHEN 'UNSUPPORTED' THEN 1"
                    + " WHEN 'FAILED' THEN 2"
                    + " ELSE 3 END,"
                    + " created_at DESC, id DESC";

    private final DocDocumentMapper documentMapper;
    private final DocChunkMetaMapper chunkMetaMapper;
    private final WebSourceMapper webSources;

    public DocumentQueryService(DocDocumentMapper documentMapper,
                                DocChunkMetaMapper chunkMetaMapper, WebSourceMapper webSources) {
        this.webSources = webSources;
        this.documentMapper = documentMapper;
        this.chunkMetaMapper = chunkMetaMapper;
    }

    /** R-11：文档列表，按状态分组且在组内按创建时间倒序；{@code status} 可选且必须是合法枚举。 */
    @Transactional(readOnly = true)
    public PageResult<DocumentView> list(int page, int size, String status) {
        validatePage(page, size);
        String normalized = normalizeStatus(status);

        var query = Wrappers.<DocDocument>query()
                .ne(normalized == null, "status", DocumentStatus.DELETED.name())
                .eq(normalized != null, "status", normalized);
        long total = documentMapper.selectCount(query);
        if (total == 0) {
            return new PageResult<>(List.of(), 0, page, size);
        }

        List<DocDocument> rows = documentMapper.selectList(query
                .last(LIST_ORDER_SQL + " LIMIT " + size + " OFFSET " + (long) (page - 1) * size));
        if (rows == null || rows.isEmpty()) {
            return new PageResult<>(List.of(), total, page, size);
        }

        List<DocumentView> items = new ArrayList<>(rows.size());
        Set<String> active = rows.stream().anyMatch(row -> row.getId().startsWith("web-"))
                ? Set.copyOf(webSources.activeIds()) : Set.of();
        for (DocDocument row : rows) {
            items.add(new DocumentView(
                    row.getId(), row.getFileName(), row.getTitle(), row.getVersion(),
                    row.getStatus(), row.getSizeBytes(), row.getChunkCount(),
                    row.getErrorMessage(), row.getCreatedAt(), row.getUpdatedAt(),
                    row.getId().startsWith("web-") ? active.contains(row.getId()) : null));
        }
        return new PageResult<>(items, total, page, size);
    }

    /** R-12：详情 + 分块清单（按 chunk_index 升序，条数等于 chunk_count）。 */
    @Transactional(readOnly = true)
    public DocumentDetailView detail(String docId) {
        DocDocument doc = documentMapper.selectById(docId);
        if (doc == null) {
            throw new ChatException(ErrorCodes.NOT_FOUND, "文档不存在：" + docId);
        }

        List<DocChunkMeta> metas = chunkMetaMapper.selectByDocIdOrderByChunkIndex(doc.getId());
        List<DocumentChunkView> chunks = new ArrayList<>(metas == null ? 0 : metas.size());
        if (metas != null) {
            for (DocChunkMeta meta : metas) {
                chunks.add(new DocumentChunkView(
                        meta.getChunkIndex() == null ? 0 : meta.getChunkIndex(),
                        meta.getSectionPath(), meta.getClause(),
                        meta.getTokenCount(), meta.getQdrantPointId()));
            }
        }

        return new DocumentDetailView(
                doc.getId(), doc.getFileName(), doc.getTitle(), doc.getVersion(),
                doc.getSource(), doc.getPermission(), doc.getMimeType(), doc.getSizeBytes(),
                doc.getSha256(), doc.getStatus(), doc.getErrorMessage(), doc.getChunkCount(),
                doc.getUploaderId(), doc.getCreatedAt(), doc.getUpdatedAt(), chunks);
    }

    private void validatePage(int page, int size) {
        if (page < 1) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "page 必须从 1 开始");
        }
        if (size < 1 || size > 100) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "size 必须在 1~100 之间");
        }
    }

    /** 空 → null（不过滤）；非法枚举 → 1001，而不是静默返回空列表。 */
    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        try {
            return DocumentStatus.valueOf(upper).name();
        } catch (IllegalArgumentException exc) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "status 非法：" + status);
        }
    }
}
