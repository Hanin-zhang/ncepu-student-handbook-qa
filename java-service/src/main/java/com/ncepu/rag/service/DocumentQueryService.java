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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 管理端文档查询（P10：R-11 列表 / R-12 详情+分块预览）。
 *
 * <p>与 {@link DocumentService} 分开是刻意的：上传/入库是一条有状态、有事务边界的链路，
 * 而这里只有只读查询，混在一起会让上传流程更难读。
 *
 * <p>列表**默认不排除 DELETED**：一期还没有删除接口，但状态枚举里有它；
 * 显式传 {@code status=DELETED} 才能查到，默认展示「全部未删除」的语义会更符合后台直觉——
 * 这里采用后者的简化：全部返回，由前端按 status 过滤。若后续需要隐藏，改一行 eq 即可。
 */
@Service
public class DocumentQueryService {

    private final DocDocumentMapper documentMapper;
    private final DocChunkMetaMapper chunkMetaMapper;

    public DocumentQueryService(DocDocumentMapper documentMapper,
                                DocChunkMetaMapper chunkMetaMapper) {
        this.documentMapper = documentMapper;
        this.chunkMetaMapper = chunkMetaMapper;
    }

    /** R-11：文档列表，按创建时间倒序；{@code status} 可选且必须是合法枚举。 */
    @Transactional(readOnly = true)
    public PageResult<DocumentView> list(int page, int size, String status) {
        validatePage(page, size);
        String normalized = normalizeStatus(status);

        var query = Wrappers.<DocDocument>query();
        if (normalized != null) {
            query.eq("status", normalized);
        }

        long total = documentMapper.selectCount(query);
        if (total == 0) {
            return new PageResult<>(List.of(), 0, page, size);
        }

        List<DocDocument> rows = documentMapper.selectList(Wrappers.<DocDocument>query()
                .eq(normalized != null, "status", normalized)
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + (long) (page - 1) * size));
        if (rows == null || rows.isEmpty()) {
            return new PageResult<>(List.of(), total, page, size);
        }

        List<DocumentView> items = new ArrayList<>(rows.size());
        for (DocDocument row : rows) {
            items.add(new DocumentView(
                    row.getId(), row.getFileName(), row.getTitle(), row.getVersion(),
                    row.getStatus(), row.getSizeBytes(), row.getChunkCount(),
                    row.getErrorMessage(), row.getCreatedAt(), row.getUpdatedAt()));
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
