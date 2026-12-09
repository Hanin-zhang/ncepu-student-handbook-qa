package com.ncepu.rag.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模型清单（P10，R-25）。
 *
 * <p><b>只维护一份配置</b>：仓库根 `config/models.yaml` 是唯一来源。
 * 构建期由 maven-resources-plugin 复制进 jar（A）；运行期若设置了
 * `MODELS_CONFIG_PATH`，优先读外部同源文件（B），方便容器挂载。
 *
 * <p><b>不读凭据</b>：yaml 里只有 id/provider/display_name，`api_key` 与 `base_url`
 * 由 Python 从环境变量读取，Java 完全不接触。
 *
 * <p><b>解析失败/文件缺失不阻断启动</b>：清单为空时白名单退化为"不校验"，
 * 宁可少校验也不能因为一个配置文件把服务起不来。
 */
@Component
public class ModelCatalog {

    private static final Logger log = LoggerFactory.getLogger(ModelCatalog.class);

    /** 单个模型的最小信息；字段名与前端契约一致。 */
    public record ModelInfo(String id, String provider, String displayName) {
    }

    private final List<ModelInfo> models;
    private final String defaultModel;
    private final Set<String> ids;

    public ModelCatalog(@Value("${app.models.config-path:}") String externalPath) {
        Loaded loaded = load(externalPath);
        this.models = List.copyOf(loaded.models());
        this.defaultModel = loaded.defaultModel();
        Set<String> idSet = new LinkedHashSet<>();
        for (ModelInfo model : models) {
            idSet.add(model.id());
        }
        this.ids = Set.copyOf(idSet);
        log.info("模型清单已加载：{} 个（默认 {}）来源={}", models.size(), defaultModel,
                loaded.source());
    }

    public List<ModelInfo> models() {
        return models;
    }

    public String defaultModel() {
        return defaultModel;
    }

    public boolean isEmpty() {
        return models.isEmpty();
    }

    /** 白名单：清单为空时视为"不校验"（配置缺失不应挡住提问）。 */
    public boolean contains(String modelId) {
        return isEmpty() || ids.contains(modelId);
    }

    // ------------------------------------------------------------------ 解析

    private Loaded load(String externalPath) {
        if (externalPath != null && !externalPath.isBlank()) {
            Path path = Path.of(externalPath);
            if (Files.isReadable(path)) {
                try (InputStream in = Files.newInputStream(path)) {
                    return parse(in, "file:" + path);
                } catch (Exception exc) {
                    log.warn("外部模型配置读取失败，回退 classpath: {}", exc.toString());
                }
            } else {
                log.warn("MODELS_CONFIG_PATH 不可读，回退 classpath: {}", externalPath);
            }
        }
        try (InputStream in = new ClassPathResource("models.yaml").getInputStream()) {
            return parse(in, "classpath:models.yaml");
        } catch (Exception exc) {
            log.warn("classpath 中没有 models.yaml，模型白名单关闭：{}", exc.toString());
            return new Loaded(List.of(), null, "none");
        }
    }

    @SuppressWarnings("unchecked")
    private Loaded parse(InputStream in, String source) {
        Map<String, Object> root = new Yaml().load(in);
        if (root == null) {
            return new Loaded(List.of(), null, source);
        }
        Object defaultModel = root.get("default_model");
        List<ModelInfo> parsed = new ArrayList<>();
        Object rawModels = root.get("models");
        if (rawModels instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> entry)) {
                    continue;
                }
                Object id = entry.get("id");
                if (id == null || String.valueOf(id).isBlank()) {
                    continue;
                }
                Object displayName = entry.get("display_name");
                Object provider = entry.get("provider");
                parsed.add(new ModelInfo(
                        String.valueOf(id),
                        provider == null ? null : String.valueOf(provider),
                        displayName == null ? String.valueOf(id) : String.valueOf(displayName)));
            }
        }
        return new Loaded(parsed, defaultModel == null ? null : String.valueOf(defaultModel), source);
    }

    private record Loaded(List<ModelInfo> models, String defaultModel, String source) {
    }
}
