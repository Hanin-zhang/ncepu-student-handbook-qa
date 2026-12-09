package com.ncepu.rag.dto;

import java.util.List;

/**
 * 模型清单（R-25）。只暴露展示所需字段：**不含 base_url / api_key**。
 *
 * @param defaultModel 服务端默认模型 id，前端可据此预选
 * @param models       可用模型（顺序即配置顺序）
 */
public record ModelListView(String defaultModel, List<ModelItem> models) {

    public ModelListView {
        models = models == null ? List.of() : List.copyOf(models);
    }

    public record ModelItem(String id, String displayName, String provider) {
    }
}
