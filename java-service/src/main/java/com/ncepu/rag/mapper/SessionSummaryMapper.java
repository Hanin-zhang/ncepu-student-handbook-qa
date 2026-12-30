package com.ncepu.rag.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 摘要和任务共用一行。revision 同时防止过期任务和重复领取覆盖较新内容。 */
public interface SessionSummaryMapper {
    record Snapshot(long throughId, String text, String subject) {}
    record Job(long sessionId, long userId, long revision, String modelId) {}
    record Round(long answerId, String question, String answer) {}

    @Select("""
            SELECT through_id, summary_text, subject FROM chat_session_summary
            WHERE session_id=#{session} AND user_id=#{user}
            """)
    Snapshot load(@Param("session") long session, @Param("user") long user);

    @Insert("""
            INSERT INTO chat_session_summary(session_id,user_id,summary_text,ready_at)
            VALUES (#{session},#{user},'',NOW(3))
            ON DUPLICATE KEY UPDATE ready_at=NOW(3), revision=revision+1
            """)
    void enqueue(@Param("session") long session, @Param("user") long user);

    @Select("""
            SELECT m.session_id,m.user_id,m.revision,s.model_id FROM chat_session_summary m
            JOIN chat_session s ON s.id=m.session_id AND s.user_id=m.user_id AND s.deleted=0
            WHERE m.ready_at <= NOW(3)
            ORDER BY m.ready_at,m.session_id LIMIT 8
            """)
    List<Job> ready();

    @Update("""
            UPDATE chat_session_summary SET ready_at=DATE_ADD(NOW(3), INTERVAL 90 SECOND), revision=revision+1
            WHERE session_id=#{sessionId} AND user_id=#{userId} AND revision=#{revision} AND ready_at<=NOW(3)
            """)
    int claim(Job job);

    // 不越过仍处于 PENDING 的问答，防止乱序完成的消息被游标跳过。
    @Select("""
            SELECT a.id,q.content AS question,a.content AS answer FROM chat_message a
            JOIN chat_message q ON q.trace_id=a.trace_id AND q.role='USER' AND q.status='OK'
                 AND q.user_id=a.user_id AND q.session_id=a.session_id
            WHERE a.session_id=#{session} AND a.user_id=#{user} AND a.id>#{after}
              AND a.role='ASSISTANT' AND a.status='OK'
              AND TRIM(a.content)<>'' AND TRIM(q.content)<>''
              AND NOT EXISTS (SELECT 1 FROM chat_message p WHERE p.session_id=a.session_id
                  AND p.user_id=a.user_id AND p.role='ASSISTANT' AND p.status IN ('PENDING','REVIEWING')
                  AND p.id>#{after} AND p.id<a.id)
            ORDER BY a.id LIMIT 128
            """)
    List<Round> batch(@Param("session") long session, @Param("user") long user, @Param("after") long after);

    @Update("""
            UPDATE chat_session_summary m JOIN chat_session s ON s.id=m.session_id AND s.user_id=m.user_id
            SET m.summary_text=#{text},m.subject=#{subject},m.through_id=#{through},m.revision=m.revision+1,
                m.ready_at=IF(#{more},NOW(3),NULL)
            WHERE m.session_id=#{job.sessionId} AND m.user_id=#{job.userId} AND s.deleted=0
              AND m.revision=#{job.revision}+1 AND m.through_id<=#{through}
            """)
    int finish(@Param("job") Job job, @Param("through") long through, @Param("text") String text,
               @Param("subject") String subject, @Param("more") boolean more);
}
