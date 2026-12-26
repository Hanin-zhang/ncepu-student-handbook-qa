package com.ncepu.rag.mapper;

import com.ncepu.rag.dto.Feedback.*;
import org.apache.ibatis.annotations.*;
import java.util.List;

public interface FeedbackMapper {
    // 与提交在同一短事务中，防止校验后会话被删除。按主键定位回答。
    @Select("""
            SELECT m.id FROM chat_message m JOIN chat_session s ON s.id=m.session_id
            WHERE m.id=#{id} AND m.user_id=#{user} AND s.user_id=#{user} AND s.deleted=0
              AND m.role='ASSISTANT' AND m.status='OK' AND CHAR_LENGTH(TRIM(m.content))>0
            FOR UPDATE
            """)
    Long lockAnswer(@Param("id") long id, @Param("user") long user);

    @Select("""
            <script>
            SELECT CAST(message_id AS CHAR), rating, reason, note, version, handled_at IS NOT NULL AS handled
            FROM chat_feedback WHERE user_id=#{user} AND message_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<State> states(@Param("user") long user, @Param("ids") List<Long> ids);

    @Insert("""
            INSERT INTO chat_feedback(message_id,user_id,rating,reason,note)
            VALUES (#{id},#{user},#{body.rating},#{body.reason},#{body.note})
            """)
    int insert(@Param("id") long id, @Param("user") long user, @Param("body") Submission body);

    @Update("""
            UPDATE chat_feedback SET rating=#{body.rating}, reason=#{body.reason},
                note=#{body.note}, version=version+1
            WHERE message_id=#{id} AND user_id=#{user} AND version=#{body.version} AND handled_at IS NULL
            """)
    int revise(@Param("id") long id, @Param("user") long user, @Param("body") Submission body);

    @Update("""
            UPDATE chat_feedback SET handled_by=#{admin}, handled_at=CURRENT_TIMESTAMP(3),
                handling_note=#{body.note}, version=version+1
            WHERE message_id=#{id} AND version=#{body.version} AND handled_at IS NULL
            """)
    int handle(@Param("id") long id, @Param("admin") long admin, @Param("body") Handling body);

    String FILTER = """
            <where>
              <if test="rating != null"> AND f.rating=#{rating} </if>
              <if test="reason != null"> AND f.reason=#{reason} </if>
              <if test="handled != null and handled"> AND f.handled_at IS NOT NULL </if>
              <if test="handled != null and !handled"> AND f.handled_at IS NULL </if>
            </where>
            """;

    String ITEM = """
            SELECT CAST(f.message_id AS CHAR),u.username,q.content AS question,f.rating,
                   f.reason,f.note,f.version,f.updated_at,f.handled_at,h.username AS handler,f.handling_note
            FROM chat_feedback f
            JOIN chat_message a ON a.id=f.message_id
            LEFT JOIN chat_message q ON q.trace_id=a.trace_id AND q.role='USER'
                AND q.user_id=a.user_id AND q.session_id=a.session_id
            LEFT JOIN sys_user u ON u.id=f.user_id
            LEFT JOIN sys_user h ON h.id=f.handled_by
            """;

    @Select("<script>SELECT COUNT(*) FROM chat_feedback f " + FILTER + "</script>")
    long count(@Param("rating") Rating rating, @Param("reason") Reason reason, @Param("handled") Boolean handled);

    @Select("<script>" + ITEM + FILTER + " ORDER BY f.updated_at DESC,f.message_id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Item> page(@Param("rating") Rating rating, @Param("reason") Reason reason,
                    @Param("handled") Boolean handled, @Param("size") int size, @Param("offset") long offset);

    @Select(ITEM + " WHERE f.message_id=#{id}")
    Item find(long id);
}
