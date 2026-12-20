package com.ncepu.rag.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;

public interface DailyQuotaMapper {

    @Select("SELECT used_count FROM user_daily_quota WHERE user_id = #{uid} AND quota_date = #{day}")
    Integer used(@Param("uid") long uid, @Param("day") LocalDate day);

    // 并发首问由联合主键串行化。不要依赖 upsert 行数区分首次写入和已有记录。
    @Insert("""
            INSERT INTO user_daily_quota (user_id, quota_date) VALUES (#{uid}, #{day})
            ON DUPLICATE KEY UPDATE used_count = used_count
            """)
    void ensureDay(@Param("uid") long uid, @Param("day") LocalDate day);

    @Update("""
            UPDATE user_daily_quota SET used_count = used_count + 1
            WHERE user_id = #{uid} AND quota_date = #{day} AND used_count < #{limit}
            """)
    int reserve(@Param("uid") long uid, @Param("day") LocalDate day, @Param("limit") int limit);

    // 只由赢得 PENDING → ERROR 的事务调用。按消息上的原扣次日期退回，兼容跨天和配置变化。
    @Update("""
            UPDATE chat_message m JOIN user_daily_quota q
              ON q.user_id = m.user_id AND q.quota_date = m.quota_date
            SET q.used_count = q.used_count - 1, m.quota_date = NULL
            WHERE m.id = #{id} AND m.role = 'ASSISTANT' AND m.status = 'ERROR' AND q.used_count > 0
            """)
    void refund(@Param("id") long assistantId);
}
