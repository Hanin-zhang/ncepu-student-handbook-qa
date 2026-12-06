package com.ncepu.rag.dto;

import java.util.List;

/**
 * 简单分页结果（P07 违禁词列表）。
 *
 * <p>没有引入分页插件，因此由服务层手工执行 {@code LIMIT/OFFSET} 并返回总数。
 * P10 的文档/日志分页若复用同一形状，可以直接用本 record。
 *
 * @param items 当前页数据
 * @param total 总条数
 * @param page  页码，从 1 开始
 * @param size  每页条数
 */
public record PageResult<T>(List<T> items, long total, long page, long size) {
}
