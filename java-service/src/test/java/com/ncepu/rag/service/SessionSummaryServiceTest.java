package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.SessionSummary;
import com.ncepu.rag.mapper.SessionSummaryMapper;
import com.ncepu.rag.mapper.SessionSummaryMapper.Job;
import com.ncepu.rag.mapper.SessionSummaryMapper.Round;
import com.ncepu.rag.mapper.SessionSummaryMapper.Snapshot;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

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
