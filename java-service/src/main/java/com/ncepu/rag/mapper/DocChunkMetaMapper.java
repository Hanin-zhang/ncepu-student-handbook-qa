package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.DocChunkMeta;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code doc_chunk_meta} 的写入（P05）。
 *
 * <p>两个方法一起保证「重传/重切后清单与当前文档严格一致」：
 * 先按 {@code doc_id} 整篇删除，再批量写入。{@code ON DUPLICATE KEY UPDATE}
 * 是第二道保险——即使调用方漏了删除，唯一的 {@code (doc_id, chunk_index)}
 * 也不会抛唯一键异常，而是覆盖成最新值（03 §10.2 {@code test_chunk_meta_persist}）。
 */
public interface DocChunkMetaMapper extends BaseMapper<DocChunkMeta> {

    @Delete("DELETE FROM doc_chunk_meta WHERE doc_id = #{docId}")
    int deleteByDocId(@Param("docId") String docId);

    @Insert("""
            <script>
            INSERT INTO doc_chunk_meta
              (doc_id, chunk_index, section_path, clause, qdrant_point_id, token_count)
            VALUES
            <foreach collection="items" item="it" separator=",">
              (#{it.docId}, #{it.chunkIndex}, #{it.sectionPath}, #{it.clause},
               #{it.qdrantPointId}, #{it.tokenCount})
            </foreach>
            ON DUPLICATE KEY UPDATE
              section_path = VALUES(section_path),
              clause = VALUES(clause),
              qdrant_point_id = VALUES(qdrant_point_id),
              token_count = VALUES(token_count)
            </script>
            """)
    int upsertBatch(@Param("items") List<DocChunkMeta> items);
}
