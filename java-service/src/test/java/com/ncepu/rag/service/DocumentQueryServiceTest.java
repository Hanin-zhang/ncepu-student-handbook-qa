package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ncepu.rag.dto.DocumentDetailView;
import com.ncepu.rag.dto.DocumentView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.entity.DocChunkMeta;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.mapper.DocChunkMetaMapper;
import com.ncepu.rag.mapper.DocDocumentMapper;
import com.ncepu.rag.mapper.WebSourceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P10：R-11 文档列表 / R-12 详情+分块预览。 */
class DocumentQueryServiceTest {

    private DocDocumentMapper documentMapper;
    private DocChunkMetaMapper chunkMetaMapper;
    private DocumentQueryService service;

    @BeforeEach
    void setUp() {
        documentMapper = mock(DocDocumentMapper.class);
        chunkMetaMapper = mock(DocChunkMetaMapper.class);
        service = new DocumentQueryService(documentMapper, chunkMetaMapper, mock(WebSourceMapper.class));
    }

    @Test
    @DisplayName("R-11：字段映射完整；status 小写也接受")
    void listMapsFields() {
        when(documentMapper.selectCount(any())).thenReturn(1L);
        when(documentMapper.selectList(any())).thenReturn(List.of(doc("d-1", "SUCCESS")));

        PageResult<DocumentView> page = service.list(1, 20, "success");

        assertThat(page.total()).isEqualTo(1);
        DocumentView item = page.items().get(0);
        assertThat(item.docId()).isEqualTo("d-1");
        assertThat(item.fileName()).isEqualTo("手册.md");
        assertThat(item.status()).isEqualTo("SUCCESS");
        assertThat(item.chunkCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("R-11：列表 SQL 按 SUCCESS → UNSUPPORTED → FAILED → 其余状态分组，组内按时间倒序")
    @SuppressWarnings("unchecked")
    void listOrdersByStatusPriority() {
        when(documentMapper.selectCount(any())).thenReturn(1L);
        when(documentMapper.selectList(any())).thenReturn(List.of(doc("d-1", "SUCCESS")));

        service.list(1, 20, null);

        ArgumentCaptor<QueryWrapper<DocDocument>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(documentMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains(
                "ORDER BY CASE status WHEN 'SUCCESS' THEN 0 WHEN 'UNSUPPORTED' THEN 1"
                        + " WHEN 'FAILED' THEN 2 ELSE 3 END, created_at DESC, id DESC LIMIT 20 OFFSET 0");
    }

    @Test
    @DisplayName("R-11：status 非法 → 1001；page/size 非法 → 1001，且都不查库")
    void listRejectsInvalidParams() {
        assertThatThrownBy(() -> service.list(1, 20, "DONE"))
                .isInstanceOf(ChatException.class).hasMessageContaining("status");
        assertThatThrownBy(() -> service.list(0, 20, null))
                .isInstanceOf(ChatException.class).hasMessageContaining("page");
        assertThatThrownBy(() -> service.list(1, 0, null))
                .isInstanceOf(ChatException.class).hasMessageContaining("size");

        verify(documentMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("R-11：空结果不触发第二条查询")
    void listEmptyShortCircuits() {
        when(documentMapper.selectCount(any())).thenReturn(0L);

        PageResult<DocumentView> page = service.list(1, 20, null);

        assertThat(page.items()).isEmpty();
        verify(documentMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("R-12：不存在 → 1004")
    void detailNotFound() {
        when(documentMapper.selectById("nope")).thenReturn(null);

        assertThatThrownBy(() -> service.detail("nope"))
                .isInstanceOf(ChatException.class)
                .satisfies(e -> assertThat(((ChatException) e).getCode()).isEqualTo(1004));
    }

    @Test
    @DisplayName("R-12：分块按 chunk_index 升序，条数与 chunk_count 一致")
    void detailReturnsOrderedChunks() {
        when(documentMapper.selectById("d-1")).thenReturn(doc("d-1", "SUCCESS"));
        when(chunkMetaMapper.selectByDocIdOrderByChunkIndex("d-1"))
                .thenReturn(List.of(chunk(1, "第一章"), chunk(2, "第二章")));

        DocumentDetailView detail = service.detail("d-1");

        assertThat(detail.chunks()).hasSize(detail.chunkCount());
        assertThat(detail.chunks()).extracting(c -> c.chunkIndex()).containsExactly(1, 2);
        assertThat(detail.chunks().get(1).sectionPath()).isEqualTo("第二章");
        assertThat(detail.chunks().get(0).tokenCount()).isEqualTo(120);
    }

    private DocDocument doc(String id, String status) {
        DocDocument doc = new DocDocument();
        doc.setId(id);
        doc.setFileName("手册.md");
        doc.setTitle("学生手册");
        doc.setVersion("2025");
        doc.setStatus(status);
        doc.setSizeBytes(1024L);
        doc.setChunkCount(2);
        doc.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        doc.setUpdatedAt(LocalDateTime.now());
        return doc;
    }

    private DocChunkMeta chunk(int index, String section) {
        DocChunkMeta meta = new DocChunkMeta();
        meta.setDocId("d-1");
        meta.setChunkIndex(index);
        meta.setSectionPath(section);
        meta.setClause("第" + index + "条");
        meta.setTokenCount(120);
        meta.setQdrantPointId("p-" + index);
        return meta;
    }
}
