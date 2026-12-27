package com.ncepu.rag.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;

class ReviewPolicyTest {
    @TempDir Path directory;

    @Test
    void reloadOnlyAValidPolicyAndKeepLastGoodOnError() throws IOException {
        Path file = directory.resolve(".env");
        Files.writeString(file, "# ANSWER_REVIEW_MODE=1\nOTHER=1");
        ReviewPolicy policy = new ReviewPolicy("0", file.toString());
        assertThat(policy.mode()).isZero();
        Files.writeString(file, "export ANSWER_REVIEW_MODE='1' # manual");
        policy.reload();
        assertThat(policy.mode()).isOne();
        for (String value : new String[]{"2", "false", "0\nANSWER_REVIEW_MODE=1", ""}) {
            Files.writeString(file, "ANSWER_REVIEW_MODE=" + value);
            policy.reload();
            assertThat(policy.mode()).isOne();
            assertThat(policy.invalid()).isTrue();
        }
        Files.delete(file);
        policy.reload();
        assertThat(policy.mode()).isOne();
        Files.writeString(file, "ANSWER_REVIEW_MODE=0");
        policy.reload();
        assertThat(policy.mode()).isZero();
        assertThat(policy.invalid()).isFalse();
    }

    @Test
    void reservedAiModeDoesNotStartAsUnreviewed() throws IOException {
        Path file = directory.resolve(".env");
        Files.writeString(file, "ANSWER_REVIEW_MODE=2");
        assertThatThrownBy(() -> new ReviewPolicy("0", file.toString()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
