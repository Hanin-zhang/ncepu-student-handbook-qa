package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.ChatCitationView;
import com.ncepu.rag.dto.ChatReq;
import com.ncepu.rag.entity.ChatCitation;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.entity.ChatRole;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.sse.ChatEventMapper;
import com.ncepu.rag.grpc.HistoryTurn;
import com.ncepu.rag.grpc.RefusalInfo;
import com.ncepu.rag.grpc.RetrievalMode;
import com.ncepu.rag.grpc.RetrievalOptions;
import com.ncepu.rag.mapper.WebSourceMapper;
import com.ncepu.rag.mapper.SessionSummaryMapper;
import com.ncepu.rag.mapper.ChatCitationMapper;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 问答编排（P09，FR-23/25/36/37）。
 *
 * <p>职责只有两段：
 * <ol>
 *   <li>{@link #prepare}：校验 → 归属 → 幂等 → 词表快照 → 落 USER/ASSISTANT 两行
 *       → 组装 {@link ChatRequest}。全部在请求线程上完成，毫秒级。</li>
 *   <li>{@link #finish}：流结束后把 ASSISTANT 行从 PENDING 改成
 *       OK/REFUSED/ERROR，并在 OK 时写引用。</li>
 * </ol>
 *
 * <p><b>事务边界</b>：绝不用一个事务包住整条流（02 §3.7.1 明确禁止）。
 * prepare 的两次 INSERT 与 finish 的 UPDATE+引用写入各是一个短事务。
 *
 * <p><b>幂等</b>：{@code uk_trace_role(trace_id, role)}。预检查之外还必须 catch
 * {@link DuplicateKeyException}——两个并发请求可能同时通过预检查，输的一方由
 * 唯一键兜底；此时事务已回滚，重查后按终态回放或返回 409。
 *
 * <p><b>日志</b>：只记 trace、消息 id、状态、计数；不记问题原文与答案正文（NFR-12）。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private static final int MAX_DOC_ID_LEN = 36;
    private static final int MAX_TITLE_LEN = 255;
    private static final int MAX_SECTION_PATH_LEN = 512;
    private static final int MAX_CLAUSE_LEN = 128;
    private static final int MAX_SOURCE_LEN = 255;
    private static final int MAX_VERSION_LEN = 32;
    private static final int MAX_SNIPPET_LEN = 512;
    private static final String REFUSAL_PREFIX = "REFUSAL_REASON_";

    private final ReviewService reviews;
    private final SessionSummaryMapper summaries;
    private final DailyQuotaService quotaService;
    private final WebSourceMapper webSources;
    private final SessionService sessionService;
    private final ChatMessageMapper messageMapper;
    private final ChatCitationMapper citationMapper;
    private final BannedWordService bannedWordService;
    private final TransactionTemplate transactionTemplate;
    private final AppProperties props;
    private final AuditService auditService;
    private final com.ncepu.rag.title.TitleService titleService;

    public ChatService(
            SessionService sessionService,
            ChatMessageMapper messageMapper,
            ChatCitationMapper citationMapper,
            BannedWordService bannedWordService,
            TransactionTemplate transactionTemplate,
            AppProperties props,
            AuditService auditService,
            com.ncepu.rag.title.TitleService titleService,
            DailyQuotaService quotaService,
            WebSourceMapper webSources, ReviewService reviews, SessionSummaryMapper summaries) {
        this.summaries = summaries;
        this.reviews = reviews;
        this.webSources = webSources;
        this.quotaService = quotaService;
        this.sessionService = sessionService;
        this.messageMapper = messageMapper;
        this.citationMapper = citationMapper;
        this.bannedWordService = bannedWordService;
        this.transactionTemplate = transactionTemplate;
        this.props = props;
        this.auditService = auditService;
        this.titleService = titleService;
    }

    // ------------------------------------------------------------------ prepare

    /**
     * 流建立前的全部准备工作。
     *
     * @throws ChatException 1001 参数 / 1003 越权 / 1004 不存在 / 4001 问题过长 /
     *                       1006 同一 trace 正在处理或上次失败
     */
    public ChatContext prepare(AuthUser user, ChatReq req, String traceId) {
        String question = req.question() == null ? "" : req.question().trim();
        if (question.isEmpty()) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "问题不能为空");
        }
        int maxLen = props.chat().questionMaxLen();
        if (question.codePointCount(0, question.length()) > maxLen) {
            throw new ChatException(ErrorCodes.QUESTION_TOO_LONG,
                    "问题长度超过上限 " + maxLen);
        }

        long requestStart = System.nanoTime();
        long sessionId = parseSessionId(req.sessionId());
        ChatSession session = sessionService.requireOwned(sessionId, user.userId());

        String effectiveTrace = TraceId.normalizeOrNew(traceId);
        if (traceId != null && !traceId.isBlank() && !TraceId.isValid(traceId)) {
            log.warn("X-Trace-Id 不符合 {}，已改用 {}", TraceId.PATTERN, effectiveTrace);
        }

        String modelId = blankToNull(session.getModelId());

        // 幂等预检查。同 trace 但问题不同 → 视为客户端复用了 trace，换新号继续；
        // 否则用户问第二句会收到第一句的回放。
        List<ChatMessage> existing = loadByTrace(effectiveTrace);
        ChatMessage assistant = findRole(existing, ChatRole.ASSISTANT);
        if (assistant != null) {
            ChatMessage existingUser = findRole(existing, ChatRole.USER);
            if (existingUser != null && !question.equals(nullToEmpty(existingUser.getContent()))) {
                log.warn("trace={} 已被不同问题占用，改用新 trace 继续", effectiveTrace);
                effectiveTrace = TraceId.newId();
            } else if (existingUser == null) {
                throw new ChatException(ErrorCodes.STATE_CONFLICT, "trace 对应消息不完整，请重试");
            } else {
                return replayOrConflict(user, session, question, modelId, effectiveTrace, assistant);
            }
        }

        BannedWordSnapshot snapshot = bannedWordService.enabledSnapshot();

        boolean titleMissing = session.getTitle() == null || session.getTitle().isBlank();
        // 新建会话的标题是「新会话」而不是空，判断自动标题要把它也算作缺失；
        // 用户手改过（title_source=USER）则永不触发。
        boolean autoTitleNeeded = "AUTO".equalsIgnoreCase(session.getTitleSource())
                && (titleMissing || "新会话".equals(session.getTitle().trim()));
        var builder = requestBuilder(user, sessionId, question, effectiveTrace, modelId, snapshot,
                Boolean.TRUE.equals(session.getMemoryEnabled()));
        boolean review = reviews.required();
        long startedNanos = System.nanoTime();

        // Lambda 捕获要求 effectively final：trace 可能因“同 trace 不同问题”被换掉，
        // 这里定稿一次，事务与异常分支都用同一个值。
        final String finalTrace = effectiveTrace;

        try {
            record Prepared(ChatContext context, boolean first) {}
            Prepared prepared = transactionTemplate.execute(status -> {
                long assistantId = insertTurn(user, sessionId, question, finalTrace, modelId, review);
                boolean first = sessionService.touch(sessionId, question, autoTitleNeeded);
                var quota = quotaService.current(user);
                var summary = summaries.load(sessionId, user.userId());
                if (summary != null) {
                    builder.setSessionSummary(summary.text()).setSummarySubject(summary.subject());
                }
                ChatRequest grpcRequest = builder.addAllHistory(loadHistory(user.userId(), sessionId,
                        assistantId, summary == null ? 0 : summary.throughId())).build();
                return new Prepared(new ChatContext(user.userId(), sessionId, assistantId, finalTrace,
                        question, modelId, grpcRequest, requestStart, null, quota, review), first);
            });
            log.debug("prepare trace={} lookup_us={} transaction_us={}", finalTrace,
                    (startedNanos - requestStart) / 1000, (System.nanoTime() - startedNanos) / 1000);
            // 首问落库成功就投递标题生成（异步；不阻塞 SSE，也不影响回答）
            if (prepared.first()) {
                titleService.submit(sessionId, question);
            }
            return prepared.context();
        } catch (DuplicateKeyException | DailyQuotaExceededException | PessimisticLockingFailureException exc) {
            // 上一请求可能刚拿到最后一次额度。回滚后重查，优先按同 trace 的结果回放或返回 409。
            // 豁免用户不锁额度行，并发插入同一唯一键也可能触发 InnoDB 死锁。
            List<ChatMessage> rows = loadByTrace(finalTrace);
            ChatMessage concurrentAssistant = findRole(rows, ChatRole.ASSISTANT);
            ChatMessage concurrentUser = findRole(rows, ChatRole.USER);
            if (concurrentAssistant == null || concurrentUser == null) {
                if (exc instanceof DailyQuotaExceededException exhausted) {
                    throw exhausted;
                }
                if (exc instanceof PessimisticLockingFailureException) {
                    throw new ChatException(ErrorCodes.STATE_CONFLICT, "并发请求冲突，请重试");
                }
                throw new ChatException(ErrorCodes.INTERNAL_ERROR, "并发写入问答记录失败，请重试");
            }
            if (!question.equals(nullToEmpty(concurrentUser.getContent()))) {
                throw new ChatException(ErrorCodes.STATE_CONFLICT, "trace 冲突，请更换 trace 后重试");
            }
            return replayOrConflict(user, session, question, modelId, finalTrace, concurrentAssistant);
        }
    }

    /** 先写 USER（OK），再写 ASSISTANT（PENDING），返回 ASSISTANT 的自增 id。 */
    private long insertTurn(AuthUser user, long sessionId, String question,
                            String traceId, String modelId, boolean review) {
        long userId = user.userId();
        // 固定写入顺序：先按账号锁定当天额度，再竞争消息唯一键。重复 trace 会回滚本次扣减。
        var quotaDate = quotaService.reserve(user);
        ChatMessage userMessage = new ChatMessage();
        userMessage.setSessionId(sessionId);
        userMessage.setUserId(userId);
        userMessage.setRole(ChatRole.USER.name());
        userMessage.setContent(question);
        userMessage.setStatus(ChatMessageStatus.OK.name());
        userMessage.setTraceId(traceId);
        messageMapper.insert(userMessage);

        ChatMessage assistant = new ChatMessage();
        assistant.setQuotaDate(quotaDate);
        assistant.setReviewMode(review ? 1 : 0);
        assistant.setSessionId(sessionId);
        assistant.setUserId(userId);
        assistant.setRole(ChatRole.ASSISTANT.name());
        assistant.setStatus(ChatMessageStatus.PENDING.name());
        assistant.setModelId(modelId);
        assistant.setTraceId(traceId);
        messageMapper.insert(assistant);

        if (assistant.getId() == null) {
            throw new ChatException(ErrorCodes.INTERNAL_ERROR, "消息落库失败：未返回主键");
        }
        return assistant.getId();
    }

    private ChatContext replayOrConflict(AuthUser user, ChatSession session, String question,
                                         String modelId, String traceId, ChatMessage assistant) {
        if (!user.userId().equals(assistant.getUserId()) || !session.getId().equals(assistant.getSessionId())) {
            throw new ChatException(ErrorCodes.STATE_CONFLICT, "trace 已被其他会话占用，请更换后重试");
        }
        ChatMessageStatus status = parseStatus(assistant.getStatus());
        switch (status) {
            case REVIEWING -> {
                return new ChatContext(user.userId(), session.getId(), assistant.getId(), traceId,
                        question, modelId, null, System.nanoTime(),
                        new ReplayData(status, "", null, List.of()));
            }
            case PENDING -> throw new ChatException(ErrorCodes.STATE_CONFLICT,
                    "同一请求正在处理中，请勿重复提交");
            case ERROR -> throw new ChatException(ErrorCodes.STATE_CONFLICT,
                    "上一次请求失败，请更换 trace 后重试");
            case OK -> {
                List<ChatCitationView> citations = loadCitationViews(assistant.getId());
                log.info("重复 trace 回放 status=OK trace={} message_id={} citations={}",
                        traceId, assistant.getId(), citations.size());
                return new ChatContext(user.userId(), session.getId(), assistant.getId(), traceId,
                        question, modelId, null, System.nanoTime(),
                        new ReplayData(status, nullToEmpty(assistant.getContent()), null, citations));
            }
            case REFUSED -> {
                String reason = assistant.getRefusalReason() == null
                        ? "UNSPECIFIED"
                        : assistant.getRefusalReason();
                log.info("重复 trace 回放 status=REFUSED trace={} message_id={}",
                        traceId, assistant.getId());
                return new ChatContext(user.userId(), session.getId(), assistant.getId(), traceId,
                        question, modelId, null, System.nanoTime(),
                        new ReplayData(status, nullToEmpty(assistant.getContent()), reason, List.of()));
            }
            default -> throw new ChatException(ErrorCodes.STATE_CONFLICT, "消息状态不支持回放");
        }
    }

    private ChatRequest.Builder requestBuilder(AuthUser user, long sessionId, String question,
                                     String traceId, String modelId, BannedWordSnapshot snapshot,
                                     boolean memoryEnabled) {
        ChatRequest.Builder builder = ChatRequest.newBuilder()
                .setUserId(String.valueOf(user.userId()))
                .setSessionId(String.valueOf(sessionId))
                .setQuestion(question)
                .setRetrieval(RetrievalOptions.newBuilder().addAllActiveWebIds(webSources.activeIds())
                        .setMode(switch (props.chat().retrievalMode()) {
                    case VECTOR -> RetrievalMode.RETRIEVAL_MODE_VECTOR;
                    case HYBRID -> RetrievalMode.RETRIEVAL_MODE_HYBRID;
                }))
                .setTraceId(traceId)
                .setBannedWordsVersion(snapshot.version())
                .setMemoryEnabled(memoryEnabled)
                .addAllBannedWords(snapshot.words());
        if (!user.roles().isEmpty()) {
            builder.addAllUserRoles(user.roles());
        }
        if (modelId != null) {
            builder.setModelId(modelId);
        }
        return builder;
    }

    private List<HistoryTurn> loadHistory(long userId, long sessionId, long assistantId, long throughId) {
        List<ChatMessage> answers = messageMapper.selectList(Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getSessionId, sessionId)
                .eq(ChatMessage::getUserId, userId)
                .eq(ChatMessage::getRole, ChatRole.ASSISTANT.name())
                .eq(ChatMessage::getStatus, ChatMessageStatus.OK.name())
                .lt(ChatMessage::getId, assistantId)
                .gt(ChatMessage::getId, throughId)
                .orderByDesc(ChatMessage::getId)
                .last("LIMIT 128"));
        if (answers.isEmpty()) {
            return List.of();
        }
        List<ChatMessage> questions = messageMapper.selectList(Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getSessionId, sessionId)
                .eq(ChatMessage::getUserId, userId)
                .eq(ChatMessage::getRole, ChatRole.USER.name())
                .eq(ChatMessage::getStatus, ChatMessageStatus.OK.name())
                .in(ChatMessage::getTraceId, answers.stream().map(ChatMessage::getTraceId).toList()));
        Map<String, String> questionsByTrace = new HashMap<>();
        for (ChatMessage question : questions) {
            questionsByTrace.put(question.getTraceId(), nullToEmpty(question.getContent()));
        }
        List<HistoryTurn> history = new ArrayList<>(answers.size() * 2);
        for (int index = answers.size() - 1; index >= 0; index--) {
            ChatMessage answer = answers.get(index);
            String question = questionsByTrace.getOrDefault(answer.getTraceId(), "");
            String content = nullToEmpty(answer.getContent());
            if (!question.isBlank() && !content.isBlank()) {
                history.add(HistoryTurn.newBuilder().setRole("user").setContent(question).build());
                history.add(HistoryTurn.newBuilder().setRole("assistant").setContent(content).build());
            }
        }
        return history;
    }

    // ------------------------------------------------------------------ finish

    /**
     * 流结束后收尾。人工审核的草稿先转为 REVIEWING，通过后再写正式正文和引用。
     *
     * <p>用 {@code WHERE status='PENDING'} 做条件更新，天然防重复收尾；
     * 影响行数为 0 说明已经收过尾（或行不存在），只记 debug，不再写引用。
     *
     * <p>直发路径沿用失败审计。审核入队失败需让 SSE 桥执行错误收尾并退次。
     */
    public void finish(ChatContext ctx, ChatOutcome outcome) {
        if (ctx == null || ctx.isReplay()) {
            return;
        }
        if (ctx.reviewRequired() && outcome.refusal() == null && outcome.error() == null) {
            // 提交失败必须向桥接层报告，不能提前通知学生“已进入审核”。
            reviews.enqueue(ctx.assistantMessageId(), outcome.answer(), outcome.citations(), latencyMs(ctx));
            return;
        }

        ChatMessageStatus status = outcome.refusal() != null
                ? ChatMessageStatus.REFUSED
                : (outcome.error() != null ? ChatMessageStatus.ERROR : ChatMessageStatus.OK);
        String content = status == ChatMessageStatus.REFUSED
                ? nullToEmpty(outcome.refusal().getMessage())
                : ctx.reviewRequired() ? "" : nullToEmpty(outcome.answer());
        String refusalReason = status == ChatMessageStatus.REFUSED
                ? storedRefusalReason(outcome.refusal())
                : null;
        int latencyMs = latencyMs(ctx);

        try {
            transactionTemplate.executeWithoutResult(tx -> {
                int affected = messageMapper.update(null, Wrappers.<ChatMessage>update()
                        .eq("id", ctx.assistantMessageId())
                        .eq("status", ChatMessageStatus.PENDING.name())
                        .set("status", status.name())
                        .set("content", content)
                        .set("refusal_reason", refusalReason)
                        .set("model_id", ctx.modelId())
                        .set("latency_ms", latencyMs));

                if (affected == 0) {
                    log.debug("消息已被收尾或不存在，跳过 message_id={} trace_id={}",
                            ctx.assistantMessageId(), ctx.traceId());
                    return;
                }
                if (status == ChatMessageStatus.ERROR && !"CLIENT_DISCONNECTED".equals(outcome.error().getCode())) {
                    quotaService.refund(ctx.assistantMessageId());
                }
                if (status == ChatMessageStatus.OK && !outcome.citations().isEmpty()) {
                    citationMapper.insert(toCitationRows(ctx.assistantMessageId(), ChatEventMapper.toViews(outcome.citations())));
                }
                summaries.enqueue(ctx.sessionId(), ctx.userId());
            });
            log.debug("问答收尾 status={} message_id={} latency_ms={} answer_len={} citations={} trace_id={}",
                    status, ctx.assistantMessageId(), latencyMs, content.length(),
                    outcome.citations().size(), ctx.traceId());
        } catch (RuntimeException exc) {
            log.error("问答收尾落库失败 message_id={} trace_id={}",
                    ctx.assistantMessageId(), ctx.traceId(), exc);
            auditFinishFailure(ctx, status);
        }
    }

    private void auditFinishFailure(ChatContext ctx, ChatMessageStatus status) {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("status", status.name());
            detail.put("messageId", ctx.assistantMessageId());
            auditService.record(AuditService.CHAT_FINISH_FAIL, ctx.userId(), "CHAT_MESSAGE",
                    String.valueOf(ctx.assistantMessageId()), "FAIL", detail, ctx.traceId());
        } catch (RuntimeException exc) {
            log.warn("写 CHAT_FINISH_FAIL 审计失败 trace_id={}: {}", ctx.traceId(), exc.toString());
        }
    }

    // ------------------------------------------------------------------ 查询/映射

    private List<ChatMessage> loadByTrace(String traceId) {
        // 字符串列名而非 Lambda：服务层单测不需要 MyBatis 的 TableInfo 缓存。
        List<ChatMessage> rows = messageMapper.selectList(
                Wrappers.<ChatMessage>query().eq("trace_id", traceId));
        return rows == null ? List.of() : rows;
    }

    private ChatMessage findRole(List<ChatMessage> rows, ChatRole role) {
        return rows.stream()
                .filter(row -> role.name().equals(row.getRole()))
                .findFirst()
                .orElse(null);
    }

    private List<ChatCitationView> loadCitationViews(long messageId) {
        List<ChatCitation> rows = citationMapper.selectList(
                Wrappers.<ChatCitation>query()
                        .eq("message_id", messageId)
                        .orderByAsc("rank_no", "id"));
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<ChatCitationView> views = new ArrayList<>(rows.size());
        for (ChatCitation row : rows) {
            views.add(new ChatCitationView(
                    row.getDocId(),
                    row.getTitle(),
                    row.getSectionPath(),
                    row.getClause(),
                    row.getSource(),
                    row.getVersion(),
                    row.getChunkIndex(),
                    row.getScore() == null ? null : row.getScore().floatValue(),
                    row.getSnippet(),
                    row.getRankNo()));
        }
        return views;
    }

    static List<ChatCitation> toCitationRows(long messageId, List<ChatCitationView> citations) {
        List<ChatCitation> rows = new ArrayList<>(citations.size());
        for (int i = 0; i < citations.size(); i++) {
            ChatCitationView citation = citations.get(i);
            ChatCitation row = new ChatCitation();
            row.setMessageId(messageId);
            row.setDocId(truncate(citation.docId(), MAX_DOC_ID_LEN));
            row.setTitle(truncate(citation.title(), MAX_TITLE_LEN));
            row.setSectionPath(truncate(citation.sectionPath(), MAX_SECTION_PATH_LEN));
            row.setClause(truncate(citation.clause(), MAX_CLAUSE_LEN));
            row.setSource(truncate(citation.source(), MAX_SOURCE_LEN));
            row.setVersion(truncate(citation.version(), MAX_VERSION_LEN));
            row.setChunkIndex(citation.chunkIndex());
            row.setScore(BigDecimal.valueOf(citation.score())
                    .setScale(4, RoundingMode.HALF_UP));
            row.setRankNo(citation.rank());
            row.setSnippet(truncate(citation.snippet(), MAX_SNIPPET_LEN));
            rows.add(row);
        }
        return rows;
    }

    /**
     * SSE 与 DB 使用同一份去前缀取值（{@code OUT_OF_DOMAIN} 等），
     * 前端永远看不到 proto 枚举名；{@code UNSPECIFIED} 落 NULL。
     */
    static String storedRefusalReason(RefusalInfo refusal) {
        if (refusal == null) {
            return null;
        }
        String name = refusal.getReason().name();
        if (name.startsWith(REFUSAL_PREFIX)) {
            name = name.substring(REFUSAL_PREFIX.length());
        }
        return "UNSPECIFIED".equals(name) ? null : name;
    }

    private int latencyMs(ChatContext ctx) {
        long elapsed = (System.nanoTime() - ctx.startedNanos()) / 1_000_000L;
        if (elapsed < 0) {
            return 0;
        }
        return elapsed > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) elapsed;
    }

    private long parseSessionId(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "sessionId 不能为空");
        }
        long sessionId;
        try {
            sessionId = Long.parseLong(value);
        } catch (NumberFormatException exc) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "sessionId 不是合法数字");
        }
        if (sessionId <= 0) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "sessionId 必须大于 0");
        }
        return sessionId;
    }

    private ChatMessageStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ChatException(ErrorCodes.STATE_CONFLICT, "消息状态缺失");
        }
        try {
            return ChatMessageStatus.valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException exc) {
            throw new ChatException(ErrorCodes.STATE_CONFLICT, "消息状态不支持回放");
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
