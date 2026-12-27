package com.ncepu.rag.service;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.regex.Pattern;

import static com.ncepu.rag.service.PolicyFetcher.invalid;

@Component
public class PolicyParser {
    private static final String TEMPLATE = ".pageArticle .article,.page_article .article,.v_news_content,#vsb_content,.TRS_Editor";
    private static final String BYLINE = ".articleAuthor,.article_author,.article-info,.publish-time";
    private static final Pattern DATE = Pattern.compile("((?:19|20)\\d{2})[年./-]\\s*(\\d{1,2})[月./-]\\s*(\\d{1,2})(?!\\d)");
    private static final Pattern SOURCE = Pattern.compile("(?:来源|发布单位)\\s*[:：]\\s*(.*?)"
            + "(?=\\s*(?:作者|时间|日期|发布时间|发布日期|浏览次数|点击量|编辑)\\s*[:：]|$)");
    private static final Pattern CHAPTER = Pattern.compile("^第[一二三四五六七八九十百零〇0-9]+章.{0,45}$");
    private static final Pattern CLAUSE = Pattern.compile("^第[一二三四五六七八九十百零〇0-9 ]{1,20}[章节条]");
    private static final Pattern SPACE = Pattern.compile("[\\p{Zs}\\s]+");

    public record Article(String title, String publisher, LocalDate publishedAt, String body, String parser) {}

    public Article parse(String html) {
        var doc = Jsoup.parse(html);
        doc.select("script,style,link,iframe,object,embed,form,nav,footer,aside,noscript,template,svg,button,"
                + "[hidden],[aria-hidden=true],[role=navigation],.hidden,.breadcrumb,.share,.related,.nextPrev,.pagination,"
                + ".attachment,.attachments,.download,.copyright,.menu,.sidebar,"
                + "[style~=(?i)(display\\s*:\\s*none|visibility\\s*:\\s*hidden)]").remove();
        Element root = doc.selectFirst(TEMPLATE);
        String parser = root == null ? "GENERIC" : "NCEPU";
        if (root == null) root = genericContent(doc);
        if (root == null || root.select("a").text().length() > root.text().length() / 2)
            throw invalid("未识别出政策正文，请使用详情页，附件请单独上传");

        String title = title(doc, root);
        if (title.isBlank() || title.matches("(?i).*(404 not found|页面不存在|网页不存在|统一身份认证|登录系统|访问受限).*"))
            throw invalid("未识别到有效标题，请使用公开的政策详情页");
        var container = root.closest(".pageArticle,.page_article");
        String info = clean((container == null ? doc : container).select(BYLINE).text());
        var source = SOURCE.matcher(info);
        String publisher = source.find() ? source.group(1).strip() : clean(doc.select("meta[name=ContentSource]").attr("content"));
        if (!DATE.matcher(info).find()) {
            // 申请截止日等正文时间不代表网页发布日期。
            var time = doc.select("article header time,article > time,time[pubdate],time[itemprop=datePublished]");
            info = doc.select("meta[name=PubDate],meta[property=article:published_time]").attr("content")
                    + " " + time.attr("datetime") + " " + time.text();
        }

        root.select(BYLINE + ",.articleTitle,.page_article_title,header,"
                + "a[href~=(?i)\\.(pdf|docx?|xlsx?|zip|rar)([?#].*)?$]").remove();
        StringBuilder out = new StringBuilder();
        append(root, out, 0);
        String body = format(out.toString(), title);
        if (body.length() > 200_000 || body.contains("\uFFFD") || root.text().length() < 80 || body.length() < 80)
            throw invalid("正文过短、过长或存在乱码，仅支持 80 至 20 万字的公开静态正文");
        return new Article(title, publisher, publishedAt(info), body, parser);
    }

    private static Element genericContent(Document doc) {
        // 找不到学校模板时，优先采用独立正文容器。禁止回退到整页，防止把栏目列表和页脚带入知识库。
        var articles = doc.select("article");
        if (articles.size() > 1) return null;
        var contents = (articles.isEmpty() ? doc : articles.first()).select(".article-content,.article");
        if (contents.size() > 1) return null;
        if (!contents.isEmpty()) return contents.first();
        if (!articles.isEmpty()) return articles.first();
        return doc.select("main,.content,div:has(> p)").stream()
                .filter(e -> e.select("> p").size() >= 2)
                .max(Comparator.comparingInt(e -> e.select("> p").text().length())).orElse(null);
    }

    private static String title(Document doc, Element root) {
        var heading = doc.selectFirst(".articleTitle h2,.articleTitle h1,#shareTitle,.page_article_title h3");
        if (heading == null) heading = root.selectFirst("h1,header h2");
        if (heading == null && root.closest("article") != null) heading = root.closest("article").selectFirst("h1,h2");
        if (heading == null) heading = doc.selectFirst("main h1,body > h1");
        if (heading != null) return clean(heading.text());
        String meta = doc.select("meta[name=ArticleTitle],meta[property=og:title]").attr("content");
        return clean(meta.isBlank() ? doc.title() : meta);
    }

    private static LocalDate publishedAt(String info) {
        var date = DATE.matcher(info);
        if (date.find()) {
            try {
                return LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)),
                        Integer.parseInt(date.group(3)));
            } catch (DateTimeException ignored) { /* 无法核实的日期留空 */ }
        }
        return null;
    }

    private static String clean(String text) {
        return SPACE.matcher(text).replaceAll(" ").strip();
    }

    private static String format(String raw, String title) {
        var lines = raw.lines().map(PolicyParser::clean).filter(s -> !s.isEmpty()).toList();
        // Word 粘贴的长标题可能被拆到开头多个段落。仅当拼接后完整匹配才删除。
        int start = 0;
        String prefix = "";
        String target = title.replace(" ", "");
        for (int i = 0; i < Math.min(4, lines.size()); i++) {
            prefix += lines.get(i).replace(" ", "");
            if (!target.startsWith(prefix)) break;
            if (target.equals(prefix)) {
                start = i + 1;
                break;
            }
        }
        var body = new StringBuilder();
        boolean table = false;
        for (int i = start; i < lines.size(); i++) {
            String line = CLAUSE.matcher(lines.get(i)).replaceFirst(m -> m.group().replace(" ", ""));
            boolean row = line.startsWith("|") && line.endsWith("|");
            if (!body.isEmpty()) body.append(table && row ? "\n" : "\n\n");
            if (CHAPTER.matcher(line).matches()) body.append("## ");
            body.append(line);
            table = row;
        }
        return body.toString();
    }

    private static void append(Node node, StringBuilder out, int depth) {
        if (depth > 80) throw invalid("网页嵌套过深，请改用文件上传");
        if (node instanceof TextNode text) {
            out.append(text.getWholeText().replaceAll("\\s+", " "));
        } else if (node instanceof Element el) {
            String tag = el.normalName();
            boolean block = el.isBlock() || tag.equals("br");
            if (block) out.append('\n');
            if (tag.equals("table")) {
                boolean header = true;
                var caption = el.selectFirst("caption");
                if (caption != null) out.append(caption.text()).append('\n');
                for (var tr : el.select("tr")) {
                    var cells = tr.select("> th, > td");
                    if (cells.isEmpty()) continue;
                    out.append('|');
                    for (var cell : cells) out.append(clean(cell.text()).replace("|", "｜")).append('|');
                    out.append('\n');
                    if (header) out.append("|").append("---|".repeat(cells.size())).append('\n');
                    header = false;
                }
            } else if (tag.equals("ol") || tag.equals("ul")) {
                int index = el.attr("start").matches("\\d{1,6}") ? Integer.parseInt(el.attr("start")) : 1;
                for (Element item : el.select("> li")) {
                    if (item.attr("value").matches("\\d{1,6}")) index = Integer.parseInt(item.attr("value"));
                    StringBuilder text = new StringBuilder();
                    append(item, text, depth + 1);
                    out.append(tag.equals("ol") ? index++ + ". " : "- ").append(text.toString().strip()).append('\n');
                }
            } else {
                for (var child : el.childNodes()) append(child, out, depth + 1);
            }
            if (block) out.append('\n');
        }
    }
}
