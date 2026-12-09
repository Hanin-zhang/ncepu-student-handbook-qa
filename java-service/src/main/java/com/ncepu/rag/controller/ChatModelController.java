package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.ModelCatalog;
import com.ncepu.rag.dto.ModelListView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * R-25：模型列表（登录即可，非管理员）。
 *
 * <p>数据来自与 Python 同一份 `config/models.yaml`，不做 RPC：
 * 模型清单是静态配置，远程查询只会把"配置不一致"变成"网络不可用"。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatModelController {

    private final ModelCatalog catalog;

    public ChatModelController(ModelCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/models")
    public ApiResponse<ModelListView> models(HttpServletRequest request) {
        List<ModelListView.ModelItem> items = catalog.models().stream()
                .map(m -> new ModelListView.ModelItem(m.id(), m.displayName(), m.provider()))
                .toList();
        return ApiResponse.ok(new ModelListView(catalog.defaultModel(), items),
                TraceId.fromRequest(request));
    }
}
