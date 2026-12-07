package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.AuditLog;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {
}
