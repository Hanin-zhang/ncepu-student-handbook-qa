package com.ncepu.rag.service;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class PolicyFetcherTest {
    private static final String DOMAIN = "www.ncepu.edu.cn";
    private static final String LINK = "https://" + DOMAIN + "/notice/index.htm";

    private PolicyFetcher fixture(Interceptor handler) {
        return new PolicyFetcher(new OkHttpClient.Builder().addInterceptor(handler));
    }

    private Response.Builder reply(Interceptor.Chain chain, int code, String type, byte[] body) {
        return new Response.Builder().request(chain.request()).code(code).protocol(Protocol.HTTP_1_1)
                .message("test").body(ResponseBody.create(body, MediaType.get(type)));
    }

    @Test
    void forbiddenRedirectIsNeverFetched() {
        AtomicInteger sent = new AtomicInteger();
        var fetcher = fixture(chain -> {
            sent.incrementAndGet();
            return reply(chain, 302, "text/html", new byte[0]).header("Location", "//127.0.0.1/policy").build();
        });
        assertThatThrownBy(() -> fetcher.fetch(LINK)).isInstanceOf(ChatException.class);
        assertThat(sent.get()).isOne();
    }

    @Test
    void acceptsPublicCrossSiteRedirectsAndChecksContentInsteadOfPathSuffix() {
        var fetcher = fixture(chain -> {
            if (chain.request().url().host().equals("example.org"))
                return reply(chain, 302, "text/html", new byte[0])
                        .header("Location", "https://other.example/page.pdf?lang=zh").build();
            return reply(chain, 200, "application/xhtml+xml", "<p>页面正文</p>".getBytes(java.nio.charset.StandardCharsets.UTF_8)).build();
        });
        var page = fetcher.fetch("http://example.org/?id=42");
        assertThat(page.canonical()).isEqualTo("https://other.example/page.pdf?lang=zh");
        assertThat(page.html()).contains("页面正文");
    }

    @Test
    void redirectLoopStopsAndReleasesSlot() {
        AtomicInteger sent = new AtomicInteger();
        var fetcher = fixture(chain -> {
            sent.incrementAndGet();
            return reply(chain, 302, "text/html", new byte[0]).header("Location", LINK).build();
        });
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> fetcher.fetch(LINK)).isInstanceOf(ChatException.class).hasMessageContaining("跳转");
        }
        assertThat(sent.get()).isEqualTo(12);
    }

    @Test
    void relativeRedirectAndLegacyPageEncoding() {
        String html = "<meta charset='gbk'><p>教学管理办法</p>";
        var fetcher = fixture(chain -> {
            if (chain.request().url().encodedPath().endsWith("index.htm")) {
                return reply(chain, 301, "text/html", new byte[0]).header("Location", "new.htm#section").build();
            }
            return reply(chain, 200, "text/html", html.getBytes(Charset.forName("GBK"))).build();
        });
        var page = fetcher.fetch(LINK + "#section");
        assertThat(page.original()).isEqualTo(LINK);
        assertThat(page.canonical()).isEqualTo(LINK.replace("index", "new"));
        assertThat(page.html()).isEqualTo(html);
    }

    @Test
    void binaryFilesAndOversizedOrMalformedResponsesDoNotReachParser() {
        var binary = fixture(chain -> reply(chain, 200, "application/pdf", new byte[100]).build());
        assertThatThrownBy(() -> binary.fetch(LINK)).isInstanceOf(ChatException.class).hasMessageContaining("HTML");
        var huge = fixture(chain -> reply(chain, 200, "text/html", new byte[PolicyFetcher.MAX_BYTES + 1]).build());
        assertThatThrownBy(() -> huge.fetch(LINK)).isInstanceOf(ChatException.class).hasMessageContaining("2 MB");
        var bad = fixture(chain -> reply(chain, 200, "text/html", new byte[]{(byte)0xff}).build());
        assertThatThrownBy(() -> bad.fetch(LINK)).isInstanceOf(ChatException.class).hasMessageContaining("编码");
    }
}
