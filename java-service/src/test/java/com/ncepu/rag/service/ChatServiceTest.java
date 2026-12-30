package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.ChatReq;
import com.ncepu.rag.entity.ChatCitation;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.entity.ChatRole;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.grpc.BannedWord;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.RefusalInfo;
import com.ncepu.rag.mapper.ChatCitationMapper;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.WebSourceMapper;
import com.ncepu.rag.mapper.SessionSummaryMapper;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.title.TitleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P09 问答编排单测（不连 MySQL / 不连 Python）。
 *
 * 覆盖 04 P09 用例：test_chat_prepare_persist_pending、test_chat_finish_ok /
 * refused / error、test_chat_idempotent_trace，以及灰区空答案与收尾失败审计。
 */
class ChatServiceTest {

    private SessionService sessionService;
    private ChatMessageMapper messageMapper;
    private ChatCitationMapper citationMapper;
    private BannedWordService bannedWordService;
    private AuditService auditService;
    private TitleService titleService;
    private ChatService service;
    private ReviewService reviews;
    private final SessionSummaryMapper summaries = mock(SessionSummaryMapper.class);

    private final AuthUser user = new AuthUser(1L, "u1", "u1", List.of("STUDENT"));

    @BeforeEach
    void setUp() {
        sessionService = mock(SessionService.class);
        messageMapper = mock(ChatMessageMapper.class);
        citationMapper = mock(ChatCitationMapper.class);
        bannedWordService = mock(BannedWordService.class);
        auditService = mock(AuditService.class);
        titleService = mock(TitleService.class);
        reviews = mock(ReviewService.class);

        service = new ChatService(sessionService, messageMapper, citationMapper,
                bannedWordService, TestTransactions.template(), props(AppProperties.SearchMode.VECTOR), auditService,
                titleService, mock(DailyQuotaService.class), mock(WebSourceMapper.class), reviews, summaries);

        when(sessionService.requireOwned(7L, 1L)).thenReturn(session());
    }

    @Test
    void reviewModeIsFixedAtPreparationEvenIfDisabledDuringGeneration() {
        when(reviews.required()).thenReturn(true);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        stubInsertIds();
        ChatContext ctx = service.prepare(user, new ChatReq("7", "转专业"), "manual");
        when(reviews.required()).thenReturn(false);
        service.finish(ctx, new ChatOutcome("未审核", List.of(), null, null));
        verify(reviews).enqueue(eq(101L), eq("未审核"), eq(List.of()), org.mockito.ArgumentMatchers.anyInt());
        verify(messageMapper, never()).update(any(), any());
    }

    @Test
    void partialManualDraftIsNotPersistedOnError() {
        when(reviews.required()).thenReturn(true);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        when(messageMapper.update(any(), any())).thenReturn(1);
        stubInsertIds();
        ChatContext ctx = service.prepare(user, new ChatReq("7", "转专业"), "interrupted");
        var error = ErrorInfo.newBuilder().setCode("LLM_INTERRUPTED").build();
        service.finish(ctx, new ChatOutcome("未审核", List.of(), null, error));
        assertThat(captureUpdate().getParamNameValuePairs().values())
                .contains("ERROR").doesNotContain("未审核");
    }

    @Test
    void hybridModeIsIncludedInChatRequest() {
        WebSourceMapper sources = mock(WebSourceMapper.class);
        when(sources.activeIds()).thenReturn(List.of("web-current"));
        service = new ChatService(sessionService, messageMapper, citationMapper,
                bannedWordService, TestTransactions.template(), props(AppProperties.SearchMode.HYBRID),
                auditService, titleService, mock(DailyQuotaService.class), sources, mock(ReviewService.class), summaries);
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        stubInsertIds();
        var request = service.prepare(user, new ChatReq("7", "转专业"), "p20").grpcRequest();
        assertThat(request.getRetrieval().getModeValue()).isEqualTo(2);
        assertThat(request.getRetrieval().getActiveWebIdsList()).containsExactly("web-current");
    }

    // ---------------------------------------------------------------- prepare

    @Test
    @DisplayName("test_chat_prepare_persist_pending：先落 USER(OK) + ASSISTANT(PENDING)，再带词表/模型调 Python")
    void preparePersistsPendingAndBuildsRequest() {
        when(messageMapper.selectList(any())).thenReturn(List.of());
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        stubInsertIds();

        ChatContext ctx = service.prepare(user, new ChatReq("7", "  转专业需要什么条件  "), "trace-1");

        assertThat(ctx.isReplay()).isFalse();
        assertThat(ctx.assistantMessageId()).isEqualTo(101L);
        assertThat(ctx.traceId()).isEqualTo("trace-1");

        ChatRequest request = ctx.grpcRequest();
        assertThat(request.getRetrieval().getModeValue()).isEqualTo(1);
        assertThat(request.getUserId()).isEqualTo("1");
        assertThat(request.getSessionId()).isEqualTo("7");
        assertThat(request.getMemoryEnabled()).isFalse();
        assertThat(request.getQuestion()).isEqualTo("转专业需要什么条件");
        assertThat(request.getTraceId()).isEqualTo("trace-1");
        assertThat(request.getModelId()).isEqualTo("glm-5.3-flash");
        assertThat(request.getBannedWordsVersion()).isEqualTo(42L);
        assertThat(request.getBannedWordsList()).extracting(BannedWord::getWord)
                .containsExactly("敏感");
        assertThat(request.getUserRolesList()).containsExactly("STUDENT");

        ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, times(2)).insert(captor.capture());
        List<ChatMessage> rows = captor.getAllValues();
        assertThat(rows.get(0).getRole()).isEqualTo(ChatRole.USER.name());
        assertThat(rows.get(0).getStatus()).isEqualTo(ChatMessageStatus.OK.name());
        assertThat(rows.get(0).getContent()).isEqualTo("转专业需要什么条件");
        assertThat(rows.get(1).getRole()).isEqualTo(ChatRole.ASSISTANT.name());
        assertThat(rows.get(1).getStatus()).isEqualTo(ChatMessageStatus.PENDING.name());
        assertThat(rows.get(1).getModelId()).isEqualTo("glm-5.3-flash");
        verify(sessionService).touch(eq(7L), eq("转专业需要什么条件"), eq(false));
    }

    @Test
    void prepareSendsCompletedConversationHistoryInChronologicalOrder() {
        ChatSession untitled = session();
        untitled.setTitle("新会话");
        untitled.setTitleSource("AUTO");
        untitled.setMemoryEnabled(true);
        when(summaries.load(7L, 1L)).thenReturn(new SessionSummaryMapper.Snapshot(8L, "previous", "topic"));
        when(sessionService.requireOwned(7L, 1L)).thenReturn(untitled);
        when(sessionService.touch(7L, "那什么时候申请？", true)).thenReturn(true);
        var firstQuestion = message(10L, ChatRole.USER, ChatMessageStatus.OK, "转专业需要什么条件？");
        var firstAnswer = message(11L, ChatRole.ASSISTANT, ChatMessageStatus.OK, "请查看教务通知。");
        var lastQuestion = message(12L, ChatRole.USER, ChatMessageStatus.OK, "有哪些限制？");
        var lastAnswer = message(13L, ChatRole.ASSISTANT, ChatMessageStatus.OK, "有年级限制。");
        lastQuestion.setTraceId("older-2");
        lastAnswer.setTraceId("older-2");
        when(messageMapper.selectList(any()))
                .thenReturn(List.of(), List.of(lastAnswer, firstAnswer), List.of(lastQuestion, firstQuestion));
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        stubInsertIds();

        var request = service.prepare(user, new ChatReq("7", "那什么时候申请？"), "trace-2").grpcRequest();

        assertThat(request.getMemoryEnabled()).isTrue();
        assertThat(request.getSessionSummary()).isEqualTo("previous");
        assertThat(request.getSummarySubject()).isEqualTo("topic");
        assertThat(request.getHistoryList())
                .extracting(turn -> turn.getRole() + " " + turn.getContent())
                .containsExactly("user 转专业需要什么条件？", "assistant 请查看教务通知。",
                        "user 有哪些限制？", "assistant 有年级限制。");
        verify(titleService).submit(7L, "那什么时候申请？");
    }

    @Test
    @DisplayName("空问题 → 1001；超长问题按码点 → 4001")
    void prepareValidatesQuestion() {
        assertThatThrownBy(() -> service.prepare(user, new ChatReq("7", "   "), "t"))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.PARAM_INVALID));

        String tooLong = "字".repeat(501);
        assertThatThrownBy(() -> service.prepare(user, new ChatReq("7", tooLong), "t"))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.QUESTION_TOO_LONG));

        verify(messageMapper, never()).insert(any(ChatMessage.class));
    }

    @Test
    @DisplayName("sessionId 非数字/非正数 → 1001")
    void prepareValidatesSessionId() {
        assertThatThrownBy(() -> service.prepare(user, new ChatReq("abc", "q"), "t"))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.PARAM_INVALID));
        assertThatThrownBy(() -> service.prepare(user, new ChatReq("0", "q"), "t"))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.PARAM_INVALID));
    }

    @Test
    @DisplayName("test_chat_idempotent_trace：同 trace 已 OK → 回放，不再落库/调 Python")
    void duplicateTraceReplaysOk() {
        ChatMessage userRow = message(100L, ChatRole.USER, ChatMessageStatus.OK, "转专业");
        ChatMessage assistantRow = message(101L, ChatRole.ASSISTANT, ChatMessageStatus.OK, "答案");
        when(messageMapper.selectList(any())).thenReturn(List.of(userRow, assistantRow));
        when(citationMapper.selectList(any())).thenReturn(List.of(citationRow()));

        ChatContext ctx = service.prepare(user, new ChatReq("7", "转专业"), "trace-1");

        assertThat(ctx.isReplay()).isTrue();
        assertThat(ctx.grpcRequest()).isNull();
        assertThat(ctx.replay().status()).isEqualTo(ChatMessageStatus.OK);
        assertThat(ctx.replay().content()).isEqualTo("答案");
        assertThat(ctx.replay().citations()).hasSize(1);
        assertThat(ctx.replay().citations().get(0).docId()).isEqualTo("doc-1");
        verify(messageMapper, never()).insert(any(ChatMessage.class));
        verify(bannedWordService, never()).enabledSnapshot();
    }

    @Test
    @DisplayName("同 trace 已 REFUSED → 回放拒答文案（原因去前缀）")
    void duplicateTraceReplaysRefused() {
        ChatMessage userRow = message(100L, ChatRole.USER, ChatMessageStatus.OK, "今天天气");
        ChatMessage assistantRow = message(101L, ChatRole.ASSISTANT, ChatMessageStatus.REFUSED, "引导语");
        assistantRow.setRefusalReason("OUT_OF_DOMAIN");
        when(messageMapper.selectList(any())).thenReturn(List.of(userRow, assistantRow));

        ChatContext ctx = service.prepare(user, new ChatReq("7", "今天天气"), "trace-1");

        assertThat(ctx.isReplay()).isTrue();
        assertThat(ctx.replay().status()).isEqualTo(ChatMessageStatus.REFUSED);
        assertThat(ctx.replay().refusalReason()).isEqualTo("OUT_OF_DOMAIN");
        assertThat(ctx.replay().content()).isEqualTo("引导语");
        assertThat(ctx.replay().citations()).isEmpty();
    }

    @Test
    @DisplayName("同 trace 仍 PENDING / 已 ERROR → 409/1006，不重复调 LLM")
    void duplicateTraceConflicts() {
        ChatMessage userRow = message(100L, ChatRole.USER, ChatMessageStatus.OK, "q");
        ChatMessage pending = message(101L, ChatRole.ASSISTANT, ChatMessageStatus.PENDING, null);
        when(messageMapper.selectList(any())).thenReturn(List.of(userRow, pending));

        assertThatThrownBy(() -> service.prepare(user, new ChatReq("7", "q"), "trace-1"))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.STATE_CONFLICT));

        ChatMessage failed = message(101L, ChatRole.ASSISTANT, ChatMessageStatus.ERROR, null);
        when(messageMapper.selectList(any())).thenReturn(List.of(userRow, failed));
        assertThatThrownBy(() -> service.prepare(user, new ChatReq("7", "q"), "trace-1"))
                .isInstanceOf(ChatException.class)
                .satisfies(exc -> assertThat(((ChatException) exc).getCode())
                        .isEqualTo(ErrorCodes.STATE_CONFLICT));
    }

    @Test
    @DisplayName("同 trace 但问题不同 → 换新 trace 继续，不回放旧答案")
    void reusedTraceWithDifferentQuestionStartsNewTurn() {
        ChatMessage oldUser = message(100L, ChatRole.USER, ChatMessageStatus.OK, "旧问题");
        ChatMessage oldAssistant = message(101L, ChatRole.ASSISTANT, ChatMessageStatus.OK, "旧答案");
        when(messageMapper.selectList(any())).thenReturn(List.of(oldUser, oldAssistant));
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        stubInsertIds();

        ChatContext ctx = service.prepare(user, new ChatReq("7", "新问题"), "trace-1");

        assertThat(ctx.isReplay()).isFalse();
        assertThat(ctx.traceId()).isNotEqualTo("trace-1");
        assertThat(ctx.grpcRequest().getTraceId()).isEqualTo(ctx.traceId());
        verify(messageMapper, times(2)).insert(any(ChatMessage.class));
    }

    @Test
    @DisplayName("并发同 trace：DuplicateKeyException 后重查并回放，不再重插")
    void concurrentDuplicateIsResolvedByRequery() {
        ChatMessage userRow = message(100L, ChatRole.USER, ChatMessageStatus.OK, "q");
        ChatMessage assistantRow = message(101L, ChatRole.ASSISTANT, ChatMessageStatus.OK, "answer");
        when(messageMapper.selectList(any())).thenReturn(List.of(), List.of(userRow, assistantRow));
        when(bannedWordService.enabledSnapshot()).thenReturn(snapshot());
        when(messageMapper.insert(any(ChatMessage.class)))
                .thenThrow(new DuplicateKeyException("dup"));
        when(citationMapper.selectList(any())).thenReturn(List.of());

        ChatContext ctx = service.prepare(user, new ChatReq("7", "q"), "trace-1");

        assertThat(ctx.isReplay()).isTrue();
        assertThat(ctx.replay().content()).isEqualTo("answer");
        verify(messageMapper, times(1)).insert(any(ChatMessage.class));
    }

    // ---------------------------------------------------------------- finish

    @Test
    @DisplayName("test_chat_finish_ok：status=OK、latency 有值、引用按 rank 落表")
    void finishOkWritesCitations() {
        when(messageMapper.update(any(), any())).thenReturn(1);
        when(citationMapper.insert(any(Collection.class))).thenReturn(List.of());

        service.finish(context(), new ChatOutcome("完整答案", List.of(citation()), null, null));

        UpdateWrapper<ChatMessage> wrapper = captureUpdate();
        assertThat(wrapper.getSqlSet()).contains("status", "content", "latency_ms");
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertThat(params.values()).contains(ChatMessageStatus.OK.name(), "完整答案");
        assertThat(params.values()).anySatisfy(value ->
                assertThat(value).isInstanceOf(Integer.class));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<ChatCitation>> captor =
                ArgumentCaptor.forClass(Collection.class);
        verify(citationMapper).insert(captor.capture());
        ChatCitation row = captor.getValue().iterator().next();
        assertThat(row.getMessageId()).isEqualTo(9L);
        assertThat(row.getDocId()).isEqualTo("doc-1");
        assertThat(row.getRankNo()).isEqualTo(1);
        assertThat(row.getScore()).isEqualByComparingTo("0.8123");
        assertThat(row.getSnippet()).isEqualTo("片段");
    }

    @Test
    @DisplayName("test_chat_finish_refused：用 refusal.message 覆盖正文、原因去前缀、不写引用")
    void finishRefusedOverwritesAnswerAndSkipsCitations() {
        when(messageMapper.update(any(), any())).thenReturn(1);

        RefusalInfo refusal = RefusalInfo.newBuilder()
                .setReason(com.ncepu.rag.grpc.RefusalReason.REFUSAL_REASON_ANSWER_BANNED)
                .setMessage("统一引导语")
                .build();
        service.finish(context(), new ChatOutcome("流出的半句话", List.of(), refusal, null));

        UpdateWrapper<ChatMessage> wrapper = captureUpdate();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertThat(params.values()).contains(ChatMessageStatus.REFUSED.name(), "统一引导语",
                "ANSWER_BANNED");
        assertThat(params.values()).doesNotContain("流出的半句话");
        verify(citationMapper, never()).insert(any(Collection.class));
    }

    @Test
    @DisplayName("test_chat_finish_error：status=ERROR，不写引用")
    void finishError() {
        when(messageMapper.update(any(), any())).thenReturn(1);

        ErrorInfo error = ErrorInfo.newBuilder().setCode("RAG_UNAVAILABLE").setMessage("down").build();
        service.finish(context(), new ChatOutcome("", List.of(), null, error));

        UpdateWrapper<ChatMessage> wrapper = captureUpdate();
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(ChatMessageStatus.ERROR.name());
        verify(citationMapper, never()).insert(any(Collection.class));
    }

    @Test
    @DisplayName("灰区：OK + 空正文 + 0 引用，不插引用且不报错")
    void finishEmptyAnswerIsOk() {
        when(messageMapper.update(any(), any())).thenReturn(1);

        service.finish(context(), new ChatOutcome("", List.of(), null, null));

        UpdateWrapper<ChatMessage> wrapper = captureUpdate();
        assertThat(wrapper.getParamNameValuePairs().values())
                .contains(ChatMessageStatus.OK.name(), "");
        verify(citationMapper, never()).insert(any(Collection.class));
    }

    @Test
    @DisplayName("重复收尾：affected=0 时不再写引用（幂等）")
    void finishTwiceIsIdempotent() {
        when(messageMapper.update(any(), any())).thenReturn(0);

        service.finish(context(), new ChatOutcome("答案", List.of(citation()), null, null));

        verify(citationMapper, never()).insert(any(Collection.class));
    }

    @Test
    @DisplayName("收尾落库失败：不抛出，写 CHAT_FINISH_FAIL 审计")
    void finishFailureIsAudited() {
        when(messageMapper.update(any(), any())).thenThrow(new RuntimeException("db down"));

        service.finish(context(), new ChatOutcome("答案", List.of(), null, null));

        verify(auditService).record(
                eq(AuditService.CHAT_FINISH_FAIL), eq(1L), eq("CHAT_MESSAGE"),
                eq("9"), eq("FAIL"), anyMap(), eq("trace-1"));
    }

    // ---------------------------------------------------------------- helpers

    private UpdateWrapper<ChatMessage> captureUpdate() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<ChatMessage>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(messageMapper).update(eq(null), captor.capture());
        return (UpdateWrapper<ChatMessage>) captor.getValue();
    }

    private void stubInsertIds() {
        AtomicLong ids = new AtomicLong(100);
        doAnswer(invocation -> {
            ChatMessage row = invocation.getArgument(0);
            row.setId(ids.getAndIncrement());
            return 1;
        }).when(messageMapper).insert(any(ChatMessage.class));
    }

    private static BannedWordSnapshot snapshot() {
        BannedWord word = BannedWord.newBuilder()
                .setWord("敏感")
                .setScope("QUESTION")
                .setMatchType("CONTAINS")
                .build();
        return new BannedWordSnapshot(List.of(word), 42L);
    }

    private static ChatSession session() {
        ChatSession row = new ChatSession();
        row.setId(7L);
        row.setUserId(1L);
        row.setTitle("会话");
        row.setModelId("glm-5.3-flash");
        row.setDeleted(0);
        return row;
    }

    private static ChatMessage message(long id, ChatRole role, ChatMessageStatus status,
                                       String content) {
        ChatMessage row = new ChatMessage();
        row.setId(id);
        row.setSessionId(7L);
        row.setUserId(1L);
        row.setRole(role.name());
        row.setStatus(status.name());
        row.setContent(content);
        row.setTraceId("trace-1");
        return row;
    }

    private static ChatCitation citationRow() {
        ChatCitation row = new ChatCitation();
        row.setMessageId(101L);
        row.setDocId("doc-1");
        row.setTitle("手册");
        row.setSectionPath("A > B");
        row.setRankNo(1);
        row.setScore(new java.math.BigDecimal("0.8123"));
        return row;
    }

    private static Citation citation() {
        return Citation.newBuilder()
                .setDocId("doc-1")
                .setTitle("手册")
                .setSectionPath("A > B")
                .setClause("第 1 条")
                .setChunkIndex(2)
                .setScore(0.8123f)
                .setSnippet("片段")
                .setRank(1)
                .build();
    }

    private static ChatContext context() {
        return new ChatContext(1L, 7L, 9L, "trace-1", "q", "glm-5.3-flash",
                ChatRequest.newBuilder().setQuestion("q").build(),
                System.nanoTime() - 5_000_000L, null);
    }

    private static AppProperties props(AppProperties.SearchMode mode) {
        return new AppProperties(
                new AppProperties.Hmac("k1", "secret", 60),
                new AppProperties.Rag("127.0.0.1", 50051,
                        new AppProperties.Rag.Tls(true, "/tmp/ca.pem", null),
                        new AppProperties.Rag.Timeouts(170000, 300000, 10000)),
                new AppProperties.Jwt("0123456789abcdef0123456789abcdef", 7200, false),
                new AppProperties.Sse(180000, 15000),
                new AppProperties.Chat(500, 10, mode),
                new AppProperties.Cors("http://localhost:5173"),
                new AppProperties.Upload(1024 * 1024, "md,txt", 524288),
                new AppProperties.DailyQuota(true, 30, java.time.ZoneId.of("Asia/Shanghai"), true));
    }
}
