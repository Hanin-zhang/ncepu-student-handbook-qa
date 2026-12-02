package com.ncepu.rag.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * P05 用例 {@code test_document_status_transition}。
 *
 * <p>判定依据是 02 §6.2.6 末尾的状态迁移白名单。这里把「合法」与「非法」两侧都钉住：
 * 只测合法迁移，等于允许实现变成「什么都能迁」。
 */
class DocumentStatusTest {

    @Test
    @DisplayName("合法迁移：PENDING→UPLOADING→PROCESSING→SUCCESS")
    void happyPathTransitionsAreLegal() {
        DocumentStatus status = DocumentStatus.PENDING;

        status = status.transitionTo(DocumentStatus.UPLOADING);
        status = status.transitionTo(DocumentStatus.PROCESSING);
        status = status.transitionTo(DocumentStatus.SUCCESS);

        assertThat(status).isEqualTo(DocumentStatus.SUCCESS);
    }

    @Test
    @DisplayName("合法迁移：PENDING→UNSUPPORTED（格式白名单不通过）")
    void pendingToUnsupportedIsLegal() {
        assertThat(DocumentStatus.PENDING.canTransitionTo(DocumentStatus.UNSUPPORTED)).isTrue();
    }

    @Test
    @DisplayName("合法迁移：UPLOADING/PROCESSING→FAILED 与 FAILED→UPLOADING（重试）")
    void failureAndRetryTransitionsAreLegal() {
        assertThat(DocumentStatus.UPLOADING.canTransitionTo(DocumentStatus.FAILED)).isTrue();
        assertThat(DocumentStatus.PROCESSING.canTransitionTo(DocumentStatus.FAILED)).isTrue();
        assertThat(DocumentStatus.FAILED.canTransitionTo(DocumentStatus.UPLOADING)).isTrue();
    }

    @Test
    @DisplayName("非法迁移：FAILED→SUCCESS / SUCCESS→UPLOADING / UNSUPPORTED→SUCCESS 必须抛异常")
    void illegalTransitionsAreRejected() {
        assertThatThrownBy(() -> DocumentStatus.FAILED.transitionTo(DocumentStatus.SUCCESS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("非法的文档状态迁移");

        assertThatThrownBy(() -> DocumentStatus.SUCCESS.transitionTo(DocumentStatus.UPLOADING))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> DocumentStatus.UNSUPPORTED.transitionTo(DocumentStatus.SUCCESS))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("PENDING 不能直接到 FAILED：参数类错误应在建记录之前拦掉")
    void pendingCannotJumpToFailed() {
        assertThat(DocumentStatus.PENDING.canTransitionTo(DocumentStatus.FAILED)).isFalse();
    }
}
