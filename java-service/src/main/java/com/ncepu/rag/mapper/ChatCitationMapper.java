package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.ChatCitation;

/** {@code chat_citation} 的 Mapper（P09）。只在答案 status=OK 时写入。 */
public interface ChatCitationMapper extends BaseMapper<ChatCitation> {
}
