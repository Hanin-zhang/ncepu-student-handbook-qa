package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.SessionCreateReq;
import com.ncepu.rag.dto.SessionCreatedResp;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.mapper.ChatSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P09 会话创建与归属校验（04 P09 用例 test_session_owner_isolation）。 */
class SessionServiceTest {

    private ChatSessionMapper mapper;
    private SessionService service;

    @BeforeEach
    void setUp() {
        mapper = mock(ChatSessionMapper.class);
        service = new SessionService(mapper);
    }

    @Test
    @DisplayName("R-05：空请求体 → 默认标题、无模型，返回字符串 sessionId")
    void createWithDefaults() {
        doAnswer(invocation -> {
            ChatSession row = invocation.getArgument(0);
            row.setId(42L);
            return 1;
        }).when(mapper).insert(any(ChatSession.class));

        SessionCreatedResp resp = service.create(7L, null);

        assertThat(resp.sessionId()).isEqualTo("42");
        ArgumentCaptor<ChatSession> captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(mapper).insert(captor.capture());
        ChatSession row = captor.getValue();
        assertThat(row.getUserId()).isEqualTo(7L);
        assertThat(row.getTitle()).isEqualTo("新会话");
        assertThat(row.getModelId()).isNull();
        assertThat(row.getDeleted()).isZero();
    }

    @Test
    @DisplayName("R-05：标题按码点截断到 128，modelId 去空白")
    void createTruncatesTitle() {
        doAnswer(invocation -> {
            ChatSession row = invocation.getArgument(0);
            row.setId(1L);
            return 1;
        }).when(mapper).insert(any(ChatSession.class));

        String title = "标".repeat(200);
        service.create(1L, new SessionCreateReq(title, "  glm-5.3-flash  "));

        ArgumentCaptor<ChatSession> captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getTitle()).hasSize(128);
        assertThat(captor.getValue().getModelId()).isEqualTo("glm-5.3-flash");
    }

    @Test
    @DisplayName("R-05：modelId 超过 64 → 1001")
    void modelIdTooLong() {
        assertThatThrownBy(() -> service.create(1L, new SessionCreateReq(null, "m".repeat(65))))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.PARAM_INVALID));
    }

    @Test
    @DisplayName("test_session_owner_isolation：他人会话 → 1003")
    void otherUsersSessionIsForbidden() {
        when(mapper.selectById(5L)).thenReturn(session(5L, 2L, 0));

        assertThatThrownBy(() -> service.requireOwned(5L, 1L))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.FORBIDDEN));
    }

    @Test
    @DisplayName("test_session_owner_isolation：不存在/已删除 → 1004")
    void missingOrDeletedSessionIsNotFound() {
        when(mapper.selectById(5L)).thenReturn(null);
        when(mapper.selectById(6L)).thenReturn(session(6L, 1L, 1));

        assertThatThrownBy(() -> service.requireOwned(5L, 1L))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.NOT_FOUND));
        assertThatThrownBy(() -> service.requireOwned(6L, 1L))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.NOT_FOUND));
    }

    @Test
    @DisplayName("归属校验通过时原样返回会话")
    void ownedSessionIsReturned() {
        ChatSession row = session(5L, 1L, 0);
        when(mapper.selectById(5L)).thenReturn(row);

        assertThat(service.requireOwned(5L, 1L)).isSameAs(row);
    }

    @Test
    @DisplayName("码点截断不会切坏代理对")
    void truncateKeepsCodePoints() {
        String text = "😀😀😀";
        assertThat(SessionService.truncateCodePoints(text, 2)).isEqualTo("😀😀");
        assertThat(SessionService.truncateCodePoints(text, 10)).isEqualTo(text);
    }

    private static ChatSession session(long id, long userId, int deleted) {
        ChatSession row = new ChatSession();
        row.setId(id);
        row.setUserId(userId);
        row.setDeleted(deleted);
        row.setTitle("t");
        return row;
    }
}
