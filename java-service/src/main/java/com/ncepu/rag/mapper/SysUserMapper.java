package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.SysUser;

/** sys_user CRUD（P08）。 */
public interface SysUserMapper extends BaseMapper<SysUser> {
    // 线程池可能乱序完成，旧事件不能覆盖较新的登录时间。
    @org.apache.ibatis.annotations.Update("""
            UPDATE sys_user SET last_login_at = #{at}
            WHERE id = #{uid} AND (last_login_at IS NULL OR last_login_at < #{at})
            """)
    int recordLogin(@org.apache.ibatis.annotations.Param("uid") long uid,
                    @org.apache.ibatis.annotations.Param("at") java.time.LocalDateTime at);
}
