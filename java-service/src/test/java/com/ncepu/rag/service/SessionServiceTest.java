package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.SessionCreateReq;
import com.ncepu.rag.dto.SessionCreatedResp;
import com.ncepu.rag.dto.MessageView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.dto.SessionTitleResp;
import com.ncepu.rag.dto.SessionView;
import com.ncepu.rag.entity.ChatCitation;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.mapper.ChatCitationMapper;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.ChatSessionMapper;
import com.ncepu.rag.mapper.FeedbackMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/** P09 会话创建与归属校验（04 P09 用例 test_session_owner_isolation）。 */
class SessionServiceTest {

    private ChatSessionMapper mapper;
    private ChatMessageMapper messageMapper;
    private ChatCitationMapper citationMapper;
    private com.ncepu.rag.config.ModelCatalog modelCatalog;
    private SessionService service;

    @BeforeEach
    void setUp() {
        mapper = mock(ChatSessionMapper.class);
        messageMapper = mock(ChatMessageMapper.class);
        citationMapper = mock(ChatCitationMapper.class);
        modelCatalog = mock(com.ncepu.rag.config.ModelCatalog.class);
        when(modelCatalog.contains(any())).thenReturn(true);
        when(modelCatalog.isEmpty()).thenReturn(false);
        service = new SessionService(mapper, messageMapper, citationMapper, mock(FeedbackMapper.class), modelCatalog, "configured");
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
        assertThat(resp.memoryEnabled()).isFalse();
        ArgumentCaptor<ChatSession> captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(mapper).insert(captor.capture());
        ChatSession row = captor.getValue();
        assertThat(row.getUserId()).isEqualTo(7L);
        assertThat(row.getTitle()).isEqualTo("新会话");
        assertThat(row.getModelId()).isNull();
        assertThat(row.getDeleted()).isZero();
        assertThat(row.getTitleSource()).isEqualTo("AUTO");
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
        service.create(1L, new SessionCreateReq(title, "  glm-5.3-flash  ", true));

        ArgumentCaptor<ChatSession> captor = ArgumentCaptor.forClass(ChatSession.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getTitle()).hasSize(128);
        assertThat(captor.getValue().getModelId()).isEqualTo("glm-5.3-flash");
        assertThat(captor.getValue().getMemoryEnabled()).isTrue();
    }

    @Test
    @DisplayName("R-05：modelId 超过 64 → 1001")
    void modelIdTooLong() {
        assertThatThrownBy(() -> service.create(1L, new SessionCreateReq(null, "m".repeat(65), null)))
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
    void onlyOwnerCanReadAndUpdateMemory() {
        var before = session(5L, 7L, 0);
        var after = session(5L, 7L, 0);
        before.setMemoryEnabled(false);
        after.setMemoryEnabled(true);
        when(mapper.selectById(5L)).thenReturn(before, before, before, after);

        assertThatThrownBy(() -> service.updateMemory(5L, 8L, true))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode()).isEqualTo(ErrorCodes.FORBIDDEN));
        verify(mapper, never()).update(isNull(), any());
        assertThat(service.getMemory(5L, 7L).memoryEnabled()).isFalse();
        assertThat(service.updateMemory(5L, 7L, true).memoryEnabled()).isTrue();
        verify(mapper).update(isNull(), any());
    }

    @Test
    void enableRequiresGatewayConfiguration() {
        var unconfigured = new SessionService(mapper, messageMapper, citationMapper, mock(FeedbackMapper.class), modelCatalog, "");
        when(mapper.selectById(5L)).thenReturn(session(5L, 7L, 0));
        assertThatThrownBy(() -> unconfigured.updateMemory(5L, 7L, true))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode()).isEqualTo(ErrorCodes.PARAM_INVALID));
        verify(mapper, never()).update(isNull(), any());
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

    // ------------------------------------------------------------------ R-04

    @Test
    @DisplayName("R-04：按最近活跃倒序，messageCount 用一次分组查询补齐")
    void listReturnsOwnSessionsWithCounts() {
        when(mapper.selectCount(any())).thenReturn(2L);
        ChatSession newer = session(2L, "第二个", LocalDateTime.now().minusMinutes(1));
        ChatSession older = session(1L, "第一个", LocalDateTime.now().minusHours(2));
        when(mapper.selectList(any())).thenReturn(List.of(newer, older));
        when(messageMapper.selectMaps(any())).thenReturn(List.of(
                Map.of("sid", 1L, "cnt", 3L),
                Map.of("sid", 2L, "cnt", 0L)));

        PageResult<SessionView> page = service.list(7L, 1, 20);

        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).extracting(SessionView::sessionId).containsExactly("2", "1");
        assertThat(page.items().get(0).messageCount()).isZero();
        assertThat(page.items().get(1).messageCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("R-04：page/size 非法 → 1001，且不查库")
    void listRejectsInvalidPaging() {
        assertThatThrownBy(() -> service.list(7L, 0, 20))
                .isInstanceOf(ChatException.class)
                .hasMessageContaining("page");
        assertThatThrownBy(() -> service.list(7L, 1, 101))
                .isInstanceOf(ChatException.class)
                .hasMessageContaining("size");
        verify(mapper, never()).selectList(any());
    }

    // ------------------------------------------------------------------ R-06

    @Test
    @DisplayName("R-06：非本人会话 → 1003；不存在/已删除 → 1004")
    void messagesChecksOwnership() {
        ChatSession others = session(5L, "别人的", LocalDateTime.now());
        others.setUserId(99L);
        when(mapper.selectById(5L)).thenReturn(others);
        assertThatThrownBy(() -> service.messages(5L, 7L, 1, 20))
                .isInstanceOf(ChatException.class)
                .satisfies(e -> assertThat(((ChatException) e).getCode()).isEqualTo(1003));

        when(mapper.selectById(6L)).thenReturn(null);
        assertThatThrownBy(() -> service.messages(6L, 7L, 1, 20))
                .isInstanceOf(ChatException.class)
                .satisfies(e -> assertThat(((ChatException) e).getCode()).isEqualTo(1004));
    }

    @Test
    @DisplayName("R-06：倒序取页后反转成正序，引用只挂在 ASSISTANT 上")
    void messagesAscendingWithCitations() {
        when(mapper.selectById(1L)).thenReturn(session(1L, "会话", LocalDateTime.now()));
        when(messageMapper.selectCount(any())).thenReturn(3L);
        ChatMessage m3 = message(3L, "ASSISTANT", "OK");
        ChatMessage m2 = message(2L, "USER", "OK");
        when(messageMapper.selectList(any())).thenReturn(List.of(m3, m2));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation(3L, 1)));

        PageResult<MessageView> page = service.messages(1L, 7L, 1, 20);

        assertThat(page.items()).extracting(MessageView::messageId).containsExactly("2", "3");
        assertThat(page.items().get(0).citations()).isEmpty();
        assertThat(page.items().get(1).citations()).hasSize(1);
        assertThat(page.items().get(1).citations().get(0).rank()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ R-07

    @Test
    @DisplayName("R-07：逻辑删只置 deleted=1，行与消息都保留")
    void softDeleteMarksFlag() {
        when(mapper.selectById(1L)).thenReturn(session(1L, "会话", LocalDateTime.now()));

        service.softDelete(1L, 7L);

        verify(mapper).update(isNull(), any());
        verify(mapper, never()).deleteById(anyLong());
    }

    @Test
    @DisplayName("R-07：重复删除 → 1004（已删除即不存在）")
    void deleteTwiceIs404() {
        ChatSession deleted = session(1L, "会话", LocalDateTime.now());
        deleted.setDeleted(1);
        when(mapper.selectById(1L)).thenReturn(deleted);

        assertThatThrownBy(() -> service.softDelete(1L, 7L))
                .isInstanceOf(ChatException.class)
                .satisfies(e -> assertThat(((ChatException) e).getCode()).isEqualTo(1004));
    }

    private ChatSession session(long id, String title, LocalDateTime updatedAt) {
        ChatSession row = new ChatSession();
        row.setId(id);
        row.setUserId(7L);
        row.setTitle(title);
        row.setDeleted(0);
        row.setUpdatedAt(updatedAt);
        return row;
    }

    private ChatMessage message(long id, String role, String status) {
        ChatMessage row = new ChatMessage();
        row.setId(id);
        row.setRole(role);
        row.setStatus(status);
        row.setContent("内容" + id);
        return row;
    }

    private ChatCitation citation(long messageId, int rank) {
        ChatCitation row = new ChatCitation();
        row.setMessageId(messageId);
        row.setDocId("doc-1");
        row.setRankNo(rank);
        row.setScore(new java.math.BigDecimal("0.8123"));
        return row;
    }

    @Test
    @DisplayName("R-05：modelId 不在清单里 → 1001，且不落库")
    void createRejectsUnknownModel() {
        when(modelCatalog.contains("not-exist")).thenReturn(false);

        assertThatThrownBy(() -> service.create(7L, new SessionCreateReq("标题", "not-exist", null)))
                .isInstanceOf(ChatException.class)
                .hasMessageContaining("模型不存在");

        verify(mapper, never()).insert(any(ChatSession.class));
    }

    @Test
    @DisplayName("R-05：清单为空（配置缺失）时不校验，保证提问链路不被配置问题挡住")
    void emptyCatalogSkipsWhitelist() {
        when(modelCatalog.isEmpty()).thenReturn(true);
        when(modelCatalog.contains("any-model")).thenReturn(true);
        doAnswer(invocation -> {
            ChatSession row = invocation.getArgument(0);
            row.setId(9L);
            return 1;
        }).when(mapper).insert(any(ChatSession.class));

        SessionCreatedResp resp = service.create(7L, new SessionCreateReq(null, "any-model", null));

        assertThat(resp.sessionId()).isEqualTo("9");
    }

    // ------------------------------------------------------------------ R-26

    @Test
    @DisplayName("R-26：改标题置 USER，且不刷新 updated_at")
    @SuppressWarnings("unchecked")
    void updateTitleMarksUser() {
        when(mapper.selectById(1L)).thenReturn(session(1L, "旧标题", LocalDateTime.now()));
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<ChatSession>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);

        SessionTitleResp resp = service.updateTitle(1L, 7L, "  转专业条件  ");

        assertThat(resp.title()).isEqualTo("转专业条件");
        assertThat(resp.titleSource()).isEqualTo("USER");
        verify(mapper).update(isNull(), captor.capture());
        var wrapper = (com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ChatSession>) captor.getValue();
        assertThat(wrapper.getParamNameValuePairs().values()).contains("转专业条件", "USER");
        assertThat(wrapper.getSqlSet()).contains("updated_at = updated_at");
    }

    @Test
    @DisplayName("R-26：空标题 / 超长 / 换行 → 1001")
    void updateTitleRejectsInvalid() {
        when(mapper.selectById(1L)).thenReturn(session(1L, "旧标题", LocalDateTime.now()));

        assertThatThrownBy(() -> service.updateTitle(1L, 7L, "   "))
                .isInstanceOf(ChatException.class).hasMessageContaining("不能为空");
        assertThatThrownBy(() -> service.updateTitle(1L, 7L, "a".repeat(129)))
                .isInstanceOf(ChatException.class).hasMessageContaining("最多");
        assertThatThrownBy(() -> service.updateTitle(1L, 7L, "换行\n标题"))
                .isInstanceOf(ChatException.class).hasMessageContaining("换行");
    }

    // ------------------------------------------------------------------ 会话模型切换

    @Test
    @DisplayName("切换模型只更新当前会话 model_id，不新建会话、不刷新 updated_at")
    @SuppressWarnings("unchecked")
    void updateModelOnlyUpdatesCurrentSession() {
        when(mapper.selectById(1L)).thenReturn(session(1L, "已有会话", LocalDateTime.now()));
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<ChatSession>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);

        var resp = service.updateModel(1L, 7L, "  deepseek-flash  ");

        assertThat(resp.sessionId()).isEqualTo("1");
        assertThat(resp.modelId()).isEqualTo("deepseek-flash");
        verify(mapper).update(isNull(), captor.capture());
        var wrapper = (com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ChatSession>) captor.getValue();
        assertThat(wrapper.getParamNameValuePairs().values()).contains("deepseek-flash");
        assertThat(wrapper.getSqlSet()).contains("updated_at = updated_at").contains("model_id");
        verify(mapper, never()).insert(any(ChatSession.class));
        verify(mapper, never()).deleteById(anyLong());
    }

    @Test
    @DisplayName("切换模型：他人会话 1003、缺失/未启用模型 1001，均不更新")
    void updateModelRejectsUnauthorizedOrInvalid() {
        when(mapper.selectById(1L)).thenReturn(session(1L, 7L, 0));
        when(mapper.selectById(2L)).thenReturn(session(2L, 99L, 0));
        when(modelCatalog.contains("not-exist")).thenReturn(false);

        assertThatThrownBy(() -> service.updateModel(2L, 7L, "deepseek-flash"))
                .isInstanceOf(ChatException.class)
                .satisfies(e -> assertThat(((ChatException) e).getCode()).isEqualTo(ErrorCodes.FORBIDDEN));
        assertThatThrownBy(() -> service.updateModel(1L, 7L, "  "))
                .isInstanceOf(ChatException.class)
                .satisfies(e -> assertThat(((ChatException) e).getCode()).isEqualTo(ErrorCodes.PARAM_INVALID));
        assertThatThrownBy(() -> service.updateModel(1L, 7L, "not-exist"))
                .isInstanceOf(ChatException.class)
                .hasMessageContaining("模型不存在");
        verify(mapper, never()).update(isNull(), any());
    }
}
