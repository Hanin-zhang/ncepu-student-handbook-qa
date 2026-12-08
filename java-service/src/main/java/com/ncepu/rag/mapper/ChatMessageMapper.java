package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.ChatMessage;

/**
 * {@code chat_message} 的 Mapper（P09）。
 *
 * <p>{@code uk_trace_role(trace_id, role)} 是幂等依据：并发同 trace 时由数据库
 * 唯一键兜底，服务层捕获 {@code DuplicateKeyException} 后重查（见 ChatService）。
 */
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {
}
