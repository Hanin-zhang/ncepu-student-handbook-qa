package com.ncepu.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ncepu.rag.entity.BannedWord;

/**
 * {@code banned_word} 的 CRUD（P07）。
 *
 * <p>P07 不需要自定义 SQL：快照、分页、唯一键冲突都通过 MyBatis-Plus 的
 * 通用方法 + 数据库唯一键完成；分页用手写 {@code LIMIT/OFFSET}，避免为
 * {@code selectPage} 引入额外的分页插件依赖。
 */
public interface BannedWordMapper extends BaseMapper<BannedWord> {
}
