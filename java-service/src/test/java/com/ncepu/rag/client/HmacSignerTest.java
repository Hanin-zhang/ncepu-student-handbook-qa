package com.ncepu.rag.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.DeleteDocumentRequest;
import com.ncepu.rag.grpc.DocumentChunk;
import com.ncepu.rag.grpc.HealthRequest;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class HmacSignerTest {
    @Test
    void previewKeepsOldDigestAndSignsChunkZero() {
        var request = com.ncepu.rag.grpc.PreviewRequest.newBuilder().setDocumentId("doc");
        assertThat(HmacPayloadBuilder.preview(request.build()))
                .isEqualTo("42af708993f52fe5e9a1a4877a3abff08c13ce28c0f3369b0217ef348df18fa7");
        assertThat(HmacPayloadBuilder.preview(request.setChunkIndex(0).build()))
                .isEqualTo("be4fa822da981f0bd83e798e0887fae088de31e54eb578c3f7b74b018a5f4e25");
    }

    @Test
    void canonicalGolden() throws Exception {
        var fixture = new ObjectMapper().readTree(Path.of("../testdata/hmac_golden.json").toFile());
        var signer = new HmacSigner(fixture.get("secret").asText());
        assertThat(fixture.get("cases").size()).isEqualTo(5);
        for (var item : fixture.get("cases")) {
            var bytes = HexFormat.of().parseHex(item.get("proto_hex").asText());
            String method = item.get("method").asText();
            String digest = switch (method) {
                case "HealthCheck" -> HmacPayloadBuilder.health(HealthRequest.parseFrom(bytes));
                case "Chat" -> HmacPayloadBuilder.chat(ChatRequest.parseFrom(bytes));
                case "DeleteDocument" -> HmacPayloadBuilder.delete(DeleteDocumentRequest.parseFrom(bytes));
                case "IngestDocument" -> {
                    var frame = DocumentChunk.parseFrom(bytes);
                    yield HmacPayloadBuilder.ingest(new RagServiceClient.IngestSpec(frame.getDocumentId(),
                            frame.getFileName(), frame.getMeta(), item.get("file_sha256").asText(),
                            frame.getTraceId(), 64));
                }
                default -> throw new AssertionError(method);
            };
            assertThat(digest).isEqualTo(item.get("digest").asText());
            String canonical = HmacSigner.canonical("rag.RagService/" + method,
                    fixture.get("timestamp").asText(), fixture.get("nonce").asText(),
                    fixture.get("trace").asText(), digest);
            assertThat(canonical).isEqualTo(item.get("canonical").asText());
            assertThat(signer.sign(canonical)).isEqualTo(item.get("signature").asText());
        }
    }
}
