package com.ncepu.rag.controller.admin;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.mapper.DocDocumentMapper;
import com.ncepu.rag.service.ChatException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AdminPreviewControllerTest {
    private final DocDocumentMapper documents = mock(DocDocumentMapper.class);
    private final RagServiceClient rag = mock(RagServiceClient.class);
    private final AdminPreviewController controller = new AdminPreviewController(documents, rag);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void readsOneChunkWithNoStore() {
        var doc = new DocDocument();
        doc.setId("doc");
        doc.setStatus("SUCCESS");
        doc.setChunkCount(1);
        when(documents.selectById("doc")).thenReturn(doc);
        request.addHeader("X-Trace-Id", "test");
        when(rag.chunkText("doc", 0, "test")).thenReturn("正文");
        var result = controller.chunk("doc", 0, request);
        assertThat(result.getBody().data()).isEqualTo("正文");
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
    }

    @Test
    void rejectsMissingDeletedOrOutOfRangeWithoutReadingText() {
        assertThat(assertThrows(ChatException.class, () -> controller.chunk("missing", 0, request))
                .getCode()).isEqualTo(ErrorCodes.NOT_FOUND);
        var doc = new DocDocument();
        doc.setStatus("DELETED");
        doc.setChunkCount(1);
        when(documents.selectById("doc")).thenReturn(doc);
        assertThat(assertThrows(ChatException.class, () -> controller.chunk("doc", 0, request))
                .getCode()).isEqualTo(ErrorCodes.STATE_CONFLICT);
        doc.setStatus("SUCCESS");
        for (int index : new int[]{-1, 1}) {
            assertThat(assertThrows(ChatException.class, () -> controller.chunk("doc", index, request))
                    .getCode()).isEqualTo(ErrorCodes.NOT_FOUND);
        }
        verifyNoInteractions(rag);
    }
}
