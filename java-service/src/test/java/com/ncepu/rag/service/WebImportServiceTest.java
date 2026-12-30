package com.ncepu.rag.service;

import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.mapper.WebSourceMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;

import java.net.InetAddress;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class WebImportServiceTest {
    private static final String BASE = "https://www.ncepu.edu.cn/";
    private static final String HTML = """
        <nav>菜单</nav><div class=pageArticle>
        <div class=articleTitle><h2>学籍管理办法</h2></div>
        <div class=articleAuthor>来源：教务处 时间：2026-01-05</div>
        <div class=article><script>trap</script><p style='display: none'>广告</p>
        <p>第一章 总则</p><p>第一条 这是学校的学籍管理规定。学生应按照学籍管理办法，按时办理注册手续。</p>
        <p>第二条 已完成注册的学生，应当参加学校教育教学计划安排的各项活动。</p>
        <table><tr><th>事项</th><th>时间</th></tr><tr><td>注册</td><td>第一周</td></tr></table>
        </div></div>
        """;

    @Test
    void acceptsPublicWebsitesAndRejectsNonPublicDestinations() throws Exception {
        var web = new PolicyFetcher();
        assertThat(web.validate("http://example.org/news?id=1").toString()).isEqualTo("http://example.org/news?id=1");
        assertThat(web.validate("https://例子.测试/通知").getHost()).startsWith("xn--");
        assertThat(web.validate("https://outside.example/file.PDF").getPath()).isEqualTo("/file.PDF");
        assertThat(web.validate(BASE + "info/a.htm#title").toString()).isEqualTo(BASE + "info/a.htm");
        for (String url : new String[]{"file:///sample", "javascript:alert(1)", "ftp://example.org",
                "http://localhost", "http://internal.local", "https://127.0.0.1", "https://127.1",
                "http://[::1]", "http://[::ffff:10.0.0.1]", "https://169.254.169.254", "http://10.0.0.1/",
                "https://user@www.ncepu.edu.cn", "https://www.ncepu.edu.cn:8000/a", "http://2130706433/"}) {
            assertThatThrownBy(() -> web.validate(url)).isInstanceOf(ChatException.class);
        }
        for (String ip : new String[]{"127.0.0.1", "192.168.0.1", "10.0.0.1", "100.64.0.1", "169.254.169.254", "168.63.129.16",
                "0.0.0.0", "172.16.0.2", "198.18.0.1", "::1", "fc00::1", "2001:db8::1", "2002:7f00:1::1", "fe80::1"}) {
            assertThat(PolicyFetcher.publicAddress(InetAddress.getByName(ip))).isFalse();
        }
        assertThat(PolicyFetcher.publicAddress(InetAddress.getByName("1.1.1.1"))).isTrue();
        assertThat(PolicyFetcher.publicAddress(InetAddress.getByName("2606:4700:4700::1111"))).isTrue();
    }

    @Test
    void htmlIsReducedToTextAndMetadata() {
        var parser = new PolicyParser();
        var article = parser.parse(HTML);
        assertThat(article.title()).isEqualTo("学籍管理办法");
        assertThat(article.publisher()).isEqualTo("教务处");
        assertThat(article.publishedAt()).hasToString("2026-01-05");
        assertThat(article.body()).contains("## 第一章", "第二条", "|事项|时间|\n|---|---|\n|注册|第一周|")
                .doesNotContain("菜单", "trap", "广告");
        assertThat(parser.parse(HTML.replace("pageArticle", "page")).parser()).isEqualTo("GENERIC");
        assertThatThrownBy(() -> parser.parse("<title>通知</title><a>附件</a>")).isInstanceOf(ChatException.class);
    }

    @Test
    void titleAndVersionAreOptionalAndSourceFallsBackToFinalHost() {
        var documents = mock(DocumentService.class);
        var fetcher = mock(PolicyFetcher.class);
        when(fetcher.fetch(BASE)).thenReturn(new PolicyFetcher.Page(BASE, "https://news.example/", "<p>公开网页正文</p>"));
        var service = new WebImportService(documents, mock(WebSourceMapper.class), fetcher, new PolicyParser());
        var p = service.preview(BASE, 3L);
        assertThat(p.title()).isEqualTo("news.example");
        assertThat(p.version()).isEqualTo("v1");
        for (String bad : new String[]{"v".repeat(33), "v1\n正文"}) {
            var req = new WebImportService.Confirmation(p.token(), null, bad, null, false, false);
            assertThatThrownBy(() -> service.confirm(req, 3L, "t")).isInstanceOf(ChatException.class);
        }
        verifyNoInteractions(documents);
        when(documents.upload(any(), eq("news.example"), eq("v1"), eq("news.example"), eq(3L), eq("t"), any()))
                .thenReturn(new UploadResult(0, "完成", "new", "SUCCESS", 1, "t"));
        var req = new WebImportService.Confirmation(p.token(), "", null, "", false, false);
        assertThat(service.confirm(req, 3L, "t").success()).isTrue();
    }

    @Test
    void previewBoundToOwnerAndRevisionAndOnlyPublishedOnSuccess() {
        var documents = mock(DocumentService.class);
        var sources = mock(WebSourceMapper.class);
        var fetcher = mock(PolicyFetcher.class);
        when(fetcher.fetch(BASE)).thenReturn(new PolicyFetcher.Page(BASE, BASE, HTML));
        var current = new WebSourceMapper.Current("old", "different", 1, "SUCCESS", "旧版", "2024");
        when(sources.current(anyString())).thenReturn(current);
        var service = new WebImportService(documents, sources, fetcher, new PolicyParser());
        var p = service.preview(BASE, 3L);
        assertThat(p.replacing()).isTrue();
        var req = new WebImportService.Confirmation(p.token(), p.title(), "2026 春季版", "", true, false);
        assertThatThrownBy(() -> service.confirm(req, 2L, "t")).isInstanceOf(ChatException.class);
        assertThatThrownBy(() -> service.confirm(new WebImportService.Confirmation(p.token(), "a", null, "", false, false),
                3L, "t")).isInstanceOf(ChatException.class);
        when(documents.upload(any(), any(), any(), any(), anyLong(), any(), any()))
                .thenReturn(new UploadResult(1,"失败","","FAILED",0,"t"))
                .thenAnswer(i -> {
                    assertThat(i.<String>getArgument(2)).isEqualTo("2026 春季版");
                    assertThat(new String(i.<MultipartFile>getArgument(0).getBytes(), java.nio.charset.StandardCharsets.UTF_8))
                            .contains(p.body());
                    i.<Consumer<String>>getArgument(6).accept("new");
                    return new UploadResult(0,"完成","new","SUCCESS",2,"t");
                });
        assertThat(service.confirm(req, 3L, "t").success()).isFalse();
        verify(sources, never()).archive(any());
        when(sources.archive(current)).thenReturn(1);
        assertThat(service.confirm(req, 3L, "t").success()).isTrue();
        verify(sources).insert(argThat(row -> row.revision()==2 && row.docId().equals("new")));
        verify(fetcher, times(1)).fetch(BASE);
        assertThatThrownBy(() -> service.confirm(req, 3L, "t")).isInstanceOf(ChatException.class);
    }
}
