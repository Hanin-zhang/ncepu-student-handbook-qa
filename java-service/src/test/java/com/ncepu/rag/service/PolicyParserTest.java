package com.ncepu.rag.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyParserTest {
    private static final String TEXT = """
        <p>第 一 章　总则</p><p>第 一 条 对于本校在校学生，学籍管理按照本办法执行。具体情况由教务处负责解释。</p>
        <p>第 二 条 注册时，学生须按本校规定携带学生证和相关证明材料，前往所属院系办理手续。</p>
        <p>第三条 本办法自发布之日起施行。</p>
        """;
    private final PolicyParser parser = new PolicyParser();

    @Test
    void campusTemplateKeepsChapterAndClauseButDropsRepeatedSplitTitle() {
        var page = parser.parse("""
            <title>学院网站</title><h1>导航栏标题</h1>
            <div class="pageArticle">
              <div class="articleTitle"><h2>本科生学籍管理办法（2020年修订）</h2></div>
              <div class="articleAuthor">作者：&nbsp; 来源：&nbsp; 时间：2022-05-31</div>
              <div class="article"><p>本科生学籍管理办法</p><p>（2020年修订）</p>
            """ + TEXT + "</div></div>");
        assertThat(page.parser()).isEqualTo("NCEPU");
        assertThat(page.title()).isEqualTo("本科生学籍管理办法（2020年修订）");
        assertThat(page.publisher()).isEmpty();
        assertThat(page.publishedAt()).isEqualTo(LocalDate.of(2022, 5, 31));
        assertThat(page.body()).startsWith("## 第一章 总则\n\n第一条")
                .contains("第二条 注册时").endsWith("第三条 本办法自发布之日起施行。");
    }

    @Test
    void scopedBylineAndHiddenElements() {
        var page = parser.parse("""
            <div class="articleAuthor">来源：旧栏目 发布时间：1999-03-02</div>
            <div class="page_article"><h3 id="shareTitle">教学管理</h3>
              <div class="article_author"><span>来源 ：教务处、本科教学质量监控中心</span>
              <span>发布时间 ：<span>2024.11.05</span></span></div>
              <div class="article"><style>跳过样式</style><script>跳过脚本</script>
                <div hidden>跳过隐藏区</div><p aria-hidden="true">跳过辅助区</p>
                <p style="display : NONE !important">跳过广告</p><nav>跳过导航</nav>
                <div class="share">跳过分享</div><div class="related">跳过相关链接</div>
                <a href="a.PDF?download=1">跳过附件</a>
                <p>详见<a href="https://example.invalid" onclick="跳过事件">本校学籍管理规定</a>。</p>
            """ + TEXT + "</div></div>");
        assertThat(page.publisher()).isEqualTo("教务处、本科教学质量监控中心");
        assertThat(page.publishedAt()).isEqualTo(LocalDate.of(2024, 11, 5));
        assertThat(page.body()).contains("详见本校学籍管理规定。").doesNotContain("跳过", "旧栏目", "https:", "onclick");
    }

    @Test
    void staticArticlePreservesNumbersTablesAndTimeConditions() {
        var page = parser.parse("""
            <title>学校</title><article><header><h1>选课要求</h1><time datetime="2025-06-21">六月</time></header>
            <div class="article-content"><ol start="3"><li><p>到院系备案</p></li><li value="5">提交材料</li></ol>
            <ul><li>离校申请</li></ul>
            <table><caption>选课批次</caption><thead><tr><th>批次</th><th>时间</th></tr></thead>
            <tbody><tr><td>第一批</td><td>第一周</td></tr><tr><td>第二批</td><td>第二周</td></tr></tbody></table>
            <p>申请截止到<time datetime="2025-09-01">9月1日</time>。</p>
            """ + TEXT + "</div></article>");
        assertThat(page.parser()).isEqualTo("GENERIC");
        assertThat(page.title()).isEqualTo("选课要求");
        assertThat(page.publishedAt()).isEqualTo(LocalDate.of(2025, 6, 21));
        assertThat(page.body()).contains("3. 到院系备案", "5. 提交材料", "- 离校申请",
                "选课批次\n\n|批次|时间|\n|---|---|\n|第一批|第一周|\n|第二批|第二周|\n\n申请截止到9月1日。")
                .doesNotContain("六月");
    }

    @Test
    void genericFallbackReadsPublishedMetadataWithoutInferringMissingDateFromBody() {
        var page = parser.parse("""
            <title>学校</title><meta name="ArticleTitle" content="休学申请细则">
            <meta name="ContentSource" content="教务处"><meta name="PubDate" content="2024-02-30">
            <div class="text"><p>请于2026年9月3日之前提交申请。</p>
            """ + TEXT + "</div>");
        assertThat(page.title()).isEqualTo("休学申请细则");
        assertThat(page.publisher()).isEqualTo("教务处");
        assertThat(page.publishedAt()).isNull();
        assertThat(page.body()).startsWith("请于2026年9月3日之前提交申请。");
        var noDate = parser.parse("<title>报名办法</title><article><p>截止到<time datetime='2026-09-03'>9月3日</time></p>"
                + TEXT + "</article>");
        assertThat(noDate.publishedAt()).isNull();
        assertThat(noDate.body()).contains("截止到9月3日");
    }

    @Test
    void ordinaryHtmlNeedsNoTemplateLongParagraphsOrTitle() {
        var simple = parser.parse("<body onload='trap()'><div>普通说明</div><iframe src='https://other.example'></iframe>"
                + "<script>trap()</script><style>trap</style><img src='bad' onerror='trap()'></body>");
        assertThat(simple.title()).isEmpty();
        assertThat(simple.body()).isEqualTo("普通说明");
        var multiple = parser.parse("<title>通告</title><nav>跳过</nav><main><article>甲</article><article>乙</article></main>");
        assertThat(multiple.body()).isEqualTo("甲\n\n乙");
    }

    @Test
    void rejectsIndexesLoginPagesAttachmentShellsAndCorruptPages() {
        for (String html : new String[]{
                "<title>仅脚本</title><script>document.write('动态内容')</script><div id='app'></div>",
                "<title>校内新闻</title><article><a href='/news'>" + TEXT + "</a></article>",
                "<title>通知</title><article><div class='attachment'>" + TEXT + "</div></article>",
                "<title>附件</title><article><ul>" + "<li></li>".repeat(100) + "</ul></article>",
                "<title>学校统一身份认证</title><article>" + TEXT + "</article>",
                "<title>通知</title><article>\uFFFD" + TEXT + "</article>",
                "<title>通知</title><article>" + "内容".repeat(100_001) + "</article>"}) {
            assertThatThrownBy(() -> parser.parse(html)).isInstanceOf(ChatException.class);
        }
    }
}
