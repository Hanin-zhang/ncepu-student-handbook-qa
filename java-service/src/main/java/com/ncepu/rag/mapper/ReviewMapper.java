package com.ncepu.rag.mapper;

import com.ncepu.rag.dto.AnswerReview.*;
import org.apache.ibatis.annotations.*;

import java.util.List;

public interface ReviewMapper {
    // 仅对本条消息和所属会话加锁，防止与删除、超时回收交叉。
    @Update("""
        UPDATE chat_message m JOIN chat_session s ON s.id=m.session_id
        SET m.status='REVIEWING', m.content=NULL, m.latency_ms=#{latency}
        WHERE m.id=#{id} AND m.status='PENDING' AND m.role='ASSISTANT'
          AND m.review_mode=1 AND s.deleted=0
        """)
    int markWaiting(long id, int latency);

    @Insert("""
        INSERT INTO chat_session_summary(session_id,user_id,summary_text,ready_at)
        SELECT session_id,user_id,'',NOW(3) FROM chat_message WHERE id=#{id} AND role='ASSISTANT'
        ON DUPLICATE KEY UPDATE ready_at=NOW(3), revision=revision+1
        """)
    void enqueueSummary(long id);

    @Insert("""
        INSERT INTO chat_review(message_id,draft_content,citations_json)
        VALUES(#{id},#{answer},#{evidence})
        """)
    int insert(long id, String answer, String evidence);

    String BASE = """
         FROM chat_review r JOIN chat_message m ON m.id=r.message_id
         JOIN chat_session s ON s.id=m.session_id AND s.deleted=0
        """;
    String ITEM = """
        SELECT CAST(r.message_id AS CHAR) AS message_id, q.content AS question,m.model_id,
               r.status,r.version,r.created_at,r.reviewed_at,
               COALESCE(u.display_name,u.username) AS reviewer,r.review_reason AS reason
        """ + BASE + """
         JOIN chat_message q ON q.trace_id=m.trace_id AND q.role='USER'
         LEFT JOIN sys_user u ON u.id=r.reviewer_id
        """;

    @Select("SELECT COUNT(*) " + BASE + " WHERE r.status=#{status}")
    long count(Status status);

    @Select(ITEM + """
         WHERE r.status=#{status}
         ORDER BY r.created_at ASC, r.message_id ASC LIMIT #{size} OFFSET #{offset}
        """)
    List<Item> waiting(Status status, int size, long offset);

    @Select(ITEM + """
         WHERE r.status=#{status}
         ORDER BY r.reviewed_at DESC, r.message_id DESC LIMIT #{size} OFFSET #{offset}
        """)
    List<Item> completed(Status status, int size, long offset);

    @Select("""
        SELECT COUNT(CASE WHEN r.status='WAITING' THEN 1 END) AS waiting,
               COUNT(CASE WHEN r.status='APPROVED' THEN 1 END) AS approved,
               COUNT(CASE WHEN r.status='REJECTED' THEN 1 END) AS rejected,
               ROUND(AVG(TIMESTAMPDIFF(SECOND,r.created_at,r.reviewed_at))) AS average_seconds
        """ + BASE + " WHERE r.status='WAITING' OR r.reviewed_at >= CURRENT_DATE()")
    Stats stats();

    @Select(ITEM + " WHERE r.message_id=#{id}")
    Item item(long id);

    @Select("SELECT draft_content AS content, citations_json AS evidence FROM chat_review WHERE message_id=#{id}")
    Draft draft(long id);

    @Update("""
        UPDATE chat_review SET status=#{status},reviewer_id=#{reviewer},review_reason=#{reason},
            reviewed_at=NOW(3),version=version+1
        WHERE message_id=#{id} AND status='WAITING' AND version=#{version}
        """)
    int decide(long id, int version, Status status, long reviewer, String reason);

    @Select("""
        SELECT d.id FROM doc_document d LEFT JOIN doc_web_source w ON w.doc_id=d.id
        WHERE d.id=#{id} AND d.status='SUCCESS' AND (w.active=1 OR w.doc_id IS NULL) FOR SHARE
        """)
    String availableSource(String id);

    @Update("""
        UPDATE chat_message m JOIN chat_session s ON s.id=m.session_id
        SET m.status=#{status},m.content=#{content},m.refusal_reason=#{refusal}
        WHERE m.id=#{id} AND m.status='REVIEWING' AND m.review_mode=1 AND s.deleted=0
        """)
    int publish(long id, String status, String content, String refusal);
}
