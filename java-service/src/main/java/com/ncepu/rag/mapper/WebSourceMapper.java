package com.ncepu.rag.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public interface WebSourceMapper {
    record Current(String docId, String contentHash, int revision, String status, String title, String version) {}
    record Source(String docId, String originalUrl, String canonicalUrl, String urlHash, String contentHash,
                  String publisher, LocalDate publishedAt, LocalDateTime fetchedAt, String parserType, int revision) {}

    @Select("""
        SELECT w.doc_id,w.content_hash,w.revision,d.status,d.title,d.version
          FROM doc_web_source w JOIN doc_document d ON d.id=w.doc_id
          WHERE w.current_url=#{urlHash}
        """)
    Current current(String urlHash);

    @Select("""
        SELECT d.title FROM doc_web_source w JOIN doc_document d ON d.id=w.doc_id
         WHERE w.content_hash=#{contentHash} AND w.active=1 AND w.url_hash<>#{urlHash}
           AND d.status='SUCCESS' LIMIT 1
        """)
    String duplicate(String contentHash, String urlHash);

    // 预览后可能有人删除或更新了旧版。只替换状态及版本仍与预览一致的记录。
    @Update("""
        UPDATE doc_web_source w JOIN doc_document d ON d.id=w.doc_id
           SET w.active=0
         WHERE w.doc_id=#{docId} AND w.active=1 AND w.revision=#{revision} AND d.status=#{status}
        """)
    int archive(Current base);

    @Insert("""
        INSERT INTO doc_web_source
        (doc_id,original_url,canonical_url,url_hash,content_hash,publisher,published_at,fetched_at,parser_type,revision)
        VALUES (#{docId},#{originalUrl},#{canonicalUrl},#{urlHash},#{contentHash},#{publisher},#{publishedAt},
                #{fetchedAt},#{parserType},#{revision})
        """)
    void insert(Source row);

    @Select("""
        SELECT w.doc_id FROM doc_web_source w JOIN doc_document d ON w.doc_id=d.id
        WHERE w.active=1 AND d.status='SUCCESS'
        """)
    List<String> activeIds();

    @Select("SELECT canonical_url FROM doc_web_source WHERE doc_id=#{docId}")
    String link(String docId);
}
