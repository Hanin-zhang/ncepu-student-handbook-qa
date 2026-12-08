package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.ChatSession;

/**
 * {@code chat_session} 的 Mapper（P09）。
 *
 * <p>只做单表 CRUD；会话列表/消息分页在 P10。分页同样不引入额外插件，
 * 由 P10 手工 {@code COUNT + LIMIT/OFFSET}（与 P07 违禁词列表口径一致）。
 */
public interface ChatSessionMapper extends BaseMapper<ChatSession> {
}
