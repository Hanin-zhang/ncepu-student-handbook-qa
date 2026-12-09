package com.ncepu.rag.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** P10：模型清单只读一份 yaml；外部路径优先，坏文件不阻断启动。 */
class ModelCatalogTest {

    @TempDir
    Path tempDir;

    private String writeYaml(String content) throws Exception {
        Path file = tempDir.resolve("models.yaml");
        Files.writeString(file, content);
        return file.toString();
    }

    @Test
    @DisplayName("外部 MODELS_CONFIG_PATH 优先：id/displayName/provider 与 default_model 正确")
    void loadsExternalFile() throws Exception {
        String path = writeYaml("""
                version: 1
                default_model: m1
                models:
                  - id: m1
                    provider: p1
                    display_name: 模型一号
                  - id: m2
                    provider: p2
                """);

        ModelCatalog catalog = new ModelCatalog(path);

        assertThat(catalog.defaultModel()).isEqualTo("m1");
        assertThat(catalog.models()).hasSize(2);
        assertThat(catalog.models().get(0).displayName()).isEqualTo("模型一号");
        // 未写 display_name 时回退成 id，避免前端显示空白
        assertThat(catalog.models().get(1).displayName()).isEqualTo("m2");
        assertThat(catalog.contains("m2")).isTrue();
        assertThat(catalog.contains("m3")).isFalse();
    }

    @Test
    @DisplayName("外部路径不可读 → 回退 classpath:models.yaml（构建期已打包进来的那份）")
    void fallsBackToClasspath() {
        ModelCatalog catalog = new ModelCatalog("/definitely/not/exists/models.yaml");

        assertThat(catalog.isEmpty()).isFalse();
        assertThat(catalog.contains("glm-5.3-flash")).isTrue();
    }

    @Test
    @DisplayName("清单为空时白名单不生效（contains 恒 true），不因配置问题挡住提问")
    void emptyCatalogAllowsAll() throws Exception {
        String path = writeYaml("version: 1\nmodels: []\n");

        ModelCatalog catalog = new ModelCatalog(path);

        assertThat(catalog.isEmpty()).isTrue();
        assertThat(catalog.contains("anything")).isTrue();
    }
}
