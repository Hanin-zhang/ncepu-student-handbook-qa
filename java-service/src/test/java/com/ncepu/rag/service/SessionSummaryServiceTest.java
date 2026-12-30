package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.config.SchedulingConfig;
import com.ncepu.rag.config.SseConfig;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.SessionSummary;
import com.ncepu.rag.mapper.SessionSummaryMapper;
import com.ncepu.rag.mapper.SessionSummaryMapper.Job;
import com.ncepu.rag.mapper.SessionSummaryMapper.Round;
import com.ncepu.rag.mapper.SessionSummaryMapper.Snapshot;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SessionSummaryServiceTest {
    private final SessionSummaryMapper db = mock(SessionSummaryMapper.class);
    private final RagServiceClient rag = mock(RagServiceClient.class);
    private final BannedWordService words = mock(BannedWordService.class);
    private final SessionSummaryService service = new SessionSummaryService(db, rag, words);
    private final Job job = new Job(7, 1, 4, "qwen");

    private void prepare() {
        when(db.ready()).thenReturn(List.of(job));
        when(db.claim(job)).thenReturn(1);
        when(db.load(7, 1)).thenReturn(new Snapshot(10, "上次摘要", "本科生转专业"));
        when(db.batch(7, 1, 10)).thenReturn(List.of(
                new Round(15, "材料呢？", "查阅手册"), new Round(22, "如何提交？", "提交申请")));
        when(words.enabledSnapshot()).thenReturn(new BannedWordSnapshot(List.of(), 123));
    }

    @Test
    void blockedSummaryAllowsHeartbeatsAndDefaultScheduledTasks() throws Exception {
        prepare();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(rag.summarizeSession(any())).thenAnswer(invocation -> {
            started.countDown();
            release.await();
            return SessionSummary.getDefaultInstance();
        });

        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(SchedulingConfig.class);
            context.registerBean("sseHeartbeatScheduler", ScheduledExecutorService.class,
                    new SseConfig()::sseHeartbeatScheduler);
            context.registerBean(SessionSummaryService.class, () -> service);
            var probe = new DefaultTaskProbe(started);
            context.registerBean(DefaultTaskProbe.class, () -> probe);
            context.refresh();
            try {
                // 等实际 @Scheduled 轮询进入阻塞的 RPC 后，再开始发送周期心跳。
                assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
                var ticks = new CountDownLatch(3);
                var heartbeat = context.getBean("sseHeartbeatScheduler", ScheduledExecutorService.class);
                var ping = heartbeat.scheduleAtFixedRate(ticks::countDown, 0, 50, TimeUnit.MILLISECONDS);
                try {
                    assertThat(ticks.await(2, TimeUnit.SECONDS)).isTrue();
                    assertThat(probe.ran.await(2, TimeUnit.SECONDS)).isTrue();
                } finally {
                    ping.cancel(false);
                }
            } finally {
                release.countDown();
            }
            verify(db, timeout(2000)).finish(job, 10, "上次摘要", "本科生转专业", false);
        }
    }

    private static class DefaultTaskProbe {
        private final CountDownLatch started;
        private final CountDownLatch ran = new CountDownLatch(1);

        DefaultTaskProbe(CountDownLatch started) {
            this.started = started;
        }

        @Scheduled(fixedDelay = 50)
        void tick() {
            if (started.getCount() == 0) ran.countDown();
        }
    }

    @Test
    void movesCursorToLastCoveredAnswerOnly() {
        prepare();
        when(rag.summarizeSession(any())).thenReturn(SessionSummary.newBuilder()
                .setText("新摘要").setSubject("本科生转专业").setCoveredTurns(1).build());
        service.poll();
        var capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(rag).summarizeSession(capture.capture());
        var request = capture.getValue();
        assertThat(request.getSessionSummary()).isEqualTo("上次摘要");
        assertThat(request.getHistoryCount()).isEqualTo(4);
        assertThat(request.getMemoryEnabled()).isFalse();
        assertThat(request.getHistory(0).getContent()).isEqualTo("材料呢？");
        verify(db).finish(job, 15, "新摘要", "本科生转专业", false);
    }

    @Test
    void alreadyClaimedOrFailedRpcNeverAdvances() {
        prepare();
        when(db.claim(job)).thenReturn(0, 1);
        service.poll();
        verifyNoInteractions(rag);
        when(rag.summarizeSession(any())).thenThrow(new IllegalStateException());
        service.poll();
        verify(db, never()).finish(any(), anyLong(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void belowThresholdKeepsExistingCheckpoint() {
        prepare();
        when(rag.summarizeSession(any())).thenReturn(SessionSummary.getDefaultInstance());
        service.poll();
        verify(db).finish(job, 10, "上次摘要", "本科生转专业", false);
    }
}
