package com.ncepu.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * {@code doc_chunk_meta} 分块清单（02 §6.2.7）。
 *
 * <p>一行对应一个文本块，只存定位信息、不存正文——正文在 Qdrant payload 里。
 * 表行数必须等于 {@code IngestResult.chunk_count} 与 Qdrant 点数，这三者一致
 * 才算入库成功（02 §6.2.7 的一致性约束）。
 */
@TableName("doc_chunk_meta")
public class DocChunkMeta {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String docId;
    private Integer chunkIndex;
    private String sectionPath;
    private String clause;
    private String qdrantPointId;
    private Integer tokenCount;
    private LocalDateTime createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getDocId() {
        return docId;
    }

    public void setDocId(String docId) {
        this.docId = docId;
    }

    public Integer getChunkIndex() {
        return chunkIndex;
    }

    public void setChunkIndex(Integer chunkIndex) {
        this.chunkIndex = chunkIndex;
    }

    public String getSectionPath() {
        return sectionPath;
    }

    public void setSectionPath(String sectionPath) {
        this.sectionPath = sectionPath;
    }

    public String getClause() {
        return clause;
    }

    public void setClause(String clause) {
        this.clause = clause;
    }

    public String getQdrantPointId() {
        return qdrantPointId;
    }

    public void setQdrantPointId(String qdrantPointId) {
        this.qdrantPointId = qdrantPointId;
    }

    public Integer getTokenCount() {
        return tokenCount;
    }

    public void setTokenCount(Integer tokenCount) {
        this.tokenCount = tokenCount;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
