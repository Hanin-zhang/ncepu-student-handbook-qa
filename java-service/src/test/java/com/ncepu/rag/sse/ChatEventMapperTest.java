package com.ncepu.rag.sse;

import com.ncepu.rag.dto.ChatSseEvents;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatEventType;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.RefusalInfo;
import com.ncepu.rag.grpc.RefusalReason;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * P09 用例 test_sse_event_mapping 的纯函数部分：帧名全集、字段、拒答原因去前缀。
 */
class ChatEventMapperTest {

    @Test
    @DisplayName("CONTENT → content 帧，携带 delta 与 seq")
    void mapsContent() {
        ChatChunk chunk = ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CONTENT)
                .setContent("根据")
                .setSeq(3)
                .build();

        SseFrame frame = ChatEventMapper.map(chunk).orElseThrow();

        assertThat(frame.event()).isEqualTo("content");
        ChatSseEvents.Content payload = (ChatSseEvents.Content) frame.data();
        assertThat(payload.delta()).isEqualTo("根据");
        assertThat(payload.seq()).isEqualTo(3);
    }

    @Test
    @DisplayName("CITATION → citation 帧，rank 缺失时回退序号")
    void mapsCitation() {
        Citation citation = Citation.newBuilder()
                .setDocId("doc-1")
                .setSectionPath("A > B")
                .setChunkIndex(2)
                .setScore(0.75f)
                .setSnippet("片段")
                .build();
        ChatChunk chunk = ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CITATION)
                .addCitations(citation)
                .build();

        SseFrame frame = ChatEventMapper.map(chunk).orElseThrow();

        assertThat(frame.event()).isEqualTo("citation");
        ChatSseEvents.Citation payload = (ChatSseEvents.Citation) frame.data();
        assertThat(payload.citations()).hasSize(1);
        assertThat(payload.citations().get(0).docId()).isEqualTo("doc-1");
        assertThat(payload.citations().get(0).rank()).isEqualTo(1);
    }

    @Test
    @DisplayName("REFUSAL → refusal 帧，原因去 REFUSAL_REASON_ 前缀")
    void mapsRefusalWithoutPrefix() {
        RefusalInfo info = RefusalInfo.newBuilder()
                .setReason(RefusalReason.REFUSAL_REASON_OUT_OF_DOMAIN)
                .setMessage("引导语")
                .build();
        ChatChunk chunk = ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_REFUSAL)
                .setRefusal(info)
                .build();

        SseFrame frame = ChatEventMapper.map(chunk).orElseThrow();

        assertThat(frame.event()).isEqualTo("refusal");
        ChatSseEvents.Refusal payload = (ChatSseEvents.Refusal) frame.data();
        assertThat(payload.reason()).isEqualTo("OUT_OF_DOMAIN");
        assertThat(payload.message()).isEqualTo("引导语");
    }

    @Test
    @DisplayName("ERROR → error 帧，code/message 原样透传")
    void mapsError() {
        ErrorInfo info = ErrorInfo.newBuilder()
                .setCode("LLM_UNAVAILABLE")
                .setMessage("模型不可用")
                .build();
        ChatChunk chunk = ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_ERROR)
                .setError(info)
                .build();

        SseFrame frame = ChatEventMapper.map(chunk).orElseThrow();

        assertThat(frame.event()).isEqualTo("error");
        ChatSseEvents.ErrorEvent payload = (ChatSseEvents.ErrorEvent) frame.data();
        assertThat(payload.code()).isEqualTo("LLM_UNAVAILABLE");
        assertThat(payload.message()).isEqualTo("模型不可用");
    }

    @Test
    @DisplayName("FINISHED/未指定 → 不映射（done 必须等 onCompleted）")
    void ignoresFinished() {
        assertThat(ChatEventMapper.map(ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_FINISHED).build())).isEmpty();
        assertThat(ChatEventMapper.map(ChatChunk.getDefaultInstance())).isEmpty();
    }

    @Test
    @DisplayName("refusalReason：null / UNSPECIFIED 的防御性取值")
    void refusalReasonFallbacks() {
        assertThat(ChatEventMapper.refusalReason(null)).isEqualTo("UNSPECIFIED");
        assertThat(ChatEventMapper.refusalReason(RefusalInfo.newBuilder()
                .setReason(RefusalReason.REFUSAL_REASON_UNSPECIFIED).build()))
                .isEqualTo("UNSPECIFIED");
    }

    @Test
    @DisplayName("引用视图保留 score 并回退 rank")
    void citationViewFallsBackRank() {
        Optional<SseFrame> frame = ChatEventMapper.map(ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CITATION)
                .addAllCitations(List.of(Citation.newBuilder().setDocId("d").build()))
                .build());

        ChatSseEvents.Citation payload = (ChatSseEvents.Citation) frame.orElseThrow().data();
        assertThat(payload.citations().get(0).rank()).isEqualTo(1);
    }
}
