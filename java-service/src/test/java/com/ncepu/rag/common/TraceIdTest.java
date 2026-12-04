package com.ncepu.rag.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TraceIdTest {

    @Test
    @DisplayName("白名单：字母数字 + . _ -，长度 1~64")
    void acceptsWhitelistedValues() {
        assertThat(TraceId.isValid("trace-1")).isTrue();
        assertThat(TraceId.isValid("p05_trace.1-a")).isTrue();
        assertThat(TraceId.isValid("a".repeat(64))).isTrue();
        assertThat(TraceId.isValid("7b1fba29e84445c09b99241803af51fa")).isTrue();
    }

    @Test
    @DisplayName("非 ASCII / 空白 / 超长 / 路径字符一律非法")
    void rejectsIllegalValues() {
        assertThat(TraceId.isValid(null)).isFalse();
        assertThat(TraceId.isValid("")).isFalse();
        assertThat(TraceId.isValid("   ")).isFalse();
        assertThat(TraceId.isValid("中文")).isFalse();
        assertThat(TraceId.isValid("café")).isFalse();
        assertThat(TraceId.isValid("a b")).isFalse();
        assertThat(TraceId.isValid("a/b")).isFalse();
        assertThat(TraceId.isValid("a:b")).isFalse();
        assertThat(TraceId.isValid("a".repeat(65))).isFalse();
    }

    @Test
    @DisplayName("normalizeOrNew：合法原样返回，非法换成 32 位十六进制")
    void normalizes() {
        assertThat(TraceId.normalizeOrNew("trace-1")).isEqualTo("trace-1");

        String replaced = TraceId.normalizeOrNew("中文");
        assertThat(TraceId.isValid(replaced)).isTrue();
        assertThat(replaced).hasSize(32).matches("[0-9a-f]{32}");

        assertThat(TraceId.isValid(TraceId.normalizeOrNew(null))).isTrue();
    }
}
