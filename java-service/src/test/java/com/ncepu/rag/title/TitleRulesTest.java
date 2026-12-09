package com.ncepu.rag.title;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** P11：标题规则引擎（Level1 / Level4）。 */
class TitleRulesTest {

    @Test
    @DisplayName("Level1：实体 + 意图组合成短标题")
    void suggestCombinesEntityAndIntent() {
        assertThat(TitleRules.suggest("请问转专业需要什么条件？", 16)).isEqualTo("转专业条件");
        assertThat(TitleRules.suggest("我想问一下图书馆几点开门", 16)).isEqualTo("图书馆时间");
        assertThat(TitleRules.suggest("宿舍晚上几点熄灯啊", 16)).isEqualTo("宿舍时间");
    }

    @Test
    @DisplayName("Level1：只命中实体、无意图 → 实体+地点；无实体则交给 Level2")
    void suggestWithoutIntent() {
        assertThat(TitleRules.suggest("图书馆在哪", 16)).isEqualTo("图书馆地点");
        assertThat(TitleRules.suggest("校园卡", 16)).isNull();
        assertThat(TitleRules.suggest("今天天气怎么样", 16)).isNull();
    }

    @Test
    @DisplayName("Level4：清理客套与标点后截断，空内容回默认")
    void fallbackCleansAndTruncates() {
        assertThat(TitleRules.fallback("请问转专业需要什么条件？", 16)).isEqualTo("转专业需要什么条件");
        assertThat(TitleRules.fallback("我想问一下关于奖学金申请的详细流程和所需材料有哪些", 16))
                .isEqualTo("关于奖学金申请的详细流程和所需材");
        assertThat(TitleRules.fallback("   ", 16)).isEqualTo("新对话");
        assertThat(TitleRules.fallback(null, 16)).isEqualTo("新对话");
    }

    @Test
    @DisplayName("Level2 结果校验：长度、套话、引号、元词")
    void validateRejectsBadOutputs() {
        assertThat(TitleRules.validate("转专业条件", 16)).isEqualTo("转专业条件");
        assertThat(TitleRules.validate("\"转专业条件\"", 16)).isEqualTo("转专业条件");
        assertThat(TitleRules.validate("根据学生手册，转专业需要…", 16)).isNull();
        assertThat(TitleRules.validate("关于转专业", 16)).isNull();
        assertThat(TitleRules.validate("我是AI助手", 16)).isNull();
        assertThat(TitleRules.validate("短", 16)).isNull();
        assertThat(TitleRules.validate("标题：转专业条件", 16)).isNull();
        assertThat(TitleRules.validate("一二三四五六七八九十一二三四五六七八", 16))
                .isEqualTo("一二三四五六七八九十一二三四五六");
    }
}
