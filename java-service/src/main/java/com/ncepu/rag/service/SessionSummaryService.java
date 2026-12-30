package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.SchedulingConfig;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.HistoryTurn;
import com.ncepu.rag.mapper.SessionSummaryMapper;
import com.ncepu.rag.mapper.SessionSummaryMapper.Job;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 只处理已提交的问答。模型调用不占用聊天事务或 SSE 线程。 */
@Service
@EnableScheduling
public class SessionSummaryService {
    private static final Logger log = LoggerFactory.getLogger(SessionSummaryService.class);
    private final SessionSummaryMapper mapper;
    private final RagServiceClient rag;
    private final BannedWordService bannedWords;

    public SessionSummaryService(SessionSummaryMapper mapper, RagServiceClient rag, BannedWordService bannedWords) {
        this.mapper = mapper;
        this.rag = rag;
        this.bannedWords = bannedWords;
    }

    @Scheduled(scheduler = SchedulingConfig.SUMMARY_SCHEDULER,
            fixedDelayString = "${app.chat.summary-poll-ms:3000}", initialDelay = 5000)
    public void poll() {
        for (Job job : mapper.ready()) {
            try {
                if (mapper.claim(job) == 1) process(job);
            } catch (RuntimeException exc) {
                // 保留旧摘要和游标，领取期限到期后重试。避免输出包含请求正文的异常消息。
                log.warn("会话摘要待重试 session={} type={}", job.sessionId(), exc.getClass().getSimpleName());
            }
        }
    }

    private void process(Job job) {
        var saved = mapper.load(job.sessionId(), job.userId());
        var batch = mapper.batch(job.sessionId(), job.userId(), saved.throughId());
        if (batch.size() < 2) {
            mapper.finish(job, saved.throughId(), saved.text(), saved.subject(), false);
            return;
        }
        var words = bannedWords.enabledSnapshot();
        var request = ChatRequest.newBuilder().setTraceId(TraceId.newId())
                .setSessionId(Long.toString(job.sessionId())).setUserId(Long.toString(job.userId()))
                .setModelId(job.modelId() == null ? "" : job.modelId())
                .setSessionSummary(saved.text()).setSummarySubject(saved.subject())
                .addAllBannedWords(words.words()).setBannedWordsVersion(words.version());
        for (var pair : batch) {
            request.addHistory(HistoryTurn.newBuilder().setRole("user").setContent(pair.question()));
            request.addHistory(HistoryTurn.newBuilder().setRole("assistant").setContent(pair.answer()));
        }
        var result = rag.summarizeSession(request.build());
        int covered = result.getCoveredTurns();
        if (covered == 0) {
            mapper.finish(job, saved.throughId(), saved.text(), saved.subject(), false);
            return;
        }
        if (covered < 0 || covered >= batch.size() || result.getText().isBlank()
                || result.getText().length() > 6000 || result.getSubject().length() > 64) {
            throw new IllegalStateException("摘要返回值不合法");
        }
        long through = batch.get(covered - 1).answerId();
        mapper.finish(job, through, result.getText(), result.getSubject(), batch.size() == 128);
    }
}
