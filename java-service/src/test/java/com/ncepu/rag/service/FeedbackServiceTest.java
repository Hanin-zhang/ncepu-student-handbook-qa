package com.ncepu.rag.service;

import com.ncepu.rag.dto.Feedback.*;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.FeedbackMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FeedbackServiceTest {
    private final FeedbackMapper mapper = mock(FeedbackMapper.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final FeedbackService service = new FeedbackService(mapper, mock(ChatMessageMapper.class),
            mock(SessionService.class), new TransactionTemplate(transactions));
    private final Submission positive = new Submission(Rating.HELPFUL, null, null, 0);

    @AfterEach void shutdown() { service.stop(); }

    @Test void writesOnWorkerAndRetriesTransientFailure() {
        AtomicReference<String> worker = new AtomicReference<>();
        when(mapper.lockAnswer(5, 8)).thenReturn(5L);
        when(mapper.insert(5, 8, positive)).thenThrow(new TransientDataAccessResourceException("busy"))
                .thenAnswer(call -> { worker.set(Thread.currentThread().getName()); return 1; });
        assertThat(service.submit(5, 8, positive).join().version()).isEqualTo(1);
        assertThat(worker.get()).startsWith("feedback-writer-");
        verify(transactions).commit(any());
        verify(transactions).rollback(any());
    }

    @Test void noConfirmationOnFailure() {
        when(mapper.lockAnswer(5, 8)).thenReturn(5L);
        when(mapper.insert(5, 8, positive)).thenThrow(new DataIntegrityViolationException("db"));
        assertThatThrownBy(() -> service.submit(5, 8, positive).join())
                .hasCauseInstanceOf(DataIntegrityViolationException.class);
        verify(mapper).insert(5, 8, positive);
    }

    @Test void rejectsInaccessibleAnswersAndBadSubmissions() {
        when(mapper.lockAnswer(5, 8)).thenReturn(null);
        assertThatThrownBy(() -> service.submit(5, 8, positive).join()).hasCauseInstanceOf(ChatException.class);
        verify(mapper, never()).insert(anyLong(), anyLong(), any());
        for (var bad : List.of(new Submission(Rating.UNHELPFUL, null, null, 0),
                new Submission(Rating.UNHELPFUL, Reason.OTHER, " ", 0),
                new Submission(Rating.HELPFUL, Reason.CITATION, null, 0),
                new Submission(Rating.UNHELPFUL, Reason.CITATION, "a".repeat(501), 0))) {
            assertThatThrownBy(() -> service.submit(5, 8, bad)).isInstanceOf(ChatException.class);
        }
    }

    @Test void sameContentIsIdempotentAndHandledAnswerStaysLocked() {
        State state = new State("5", Rating.HELPFUL, null, null, 2, true);
        when(mapper.lockAnswer(5, 8)).thenReturn(5L);
        when(mapper.states(8, List.of(5L))).thenReturn(List.of(state));
        assertThat(service.submit(5, 8, positive).join()).isEqualTo(state);
        var negative = new Submission(Rating.UNHELPFUL, Reason.CITATION, null, 2);
        assertThatThrownBy(() -> service.submit(5, 8, negative).join()).hasCauseInstanceOf(ChatException.class);
        verify(mapper, never()).revise(anyLong(), anyLong(), any());
    }

    @Test void rejectsStaleStudentAndAdminChanges() {
        when(mapper.lockAnswer(5, 8)).thenReturn(5L);
        when(mapper.states(8, List.of(5L))).thenReturn(List.of(
                new State("5", Rating.UNHELPFUL, Reason.INCOMPLETE, null, 1, false)));
        assertThatThrownBy(() -> service.submit(5, 8, positive).join()).hasCauseInstanceOf(ChatException.class);
        assertThatThrownBy(() -> service.handle(5, 3, new Handling(1, "")).join())
                .hasCauseInstanceOf(ChatException.class);
    }
}
