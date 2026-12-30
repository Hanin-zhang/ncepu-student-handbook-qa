package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.mapper.WebSourceMapper;
import com.ncepu.rag.mapper.WebSourceMapper.Current;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.ncepu.rag.service.PolicyFetcher.invalid;

@Service
public class WebImportService {
    private final DocumentService documents;
    private final WebSourceMapper sources;
    private final PolicyFetcher fetcher;
    private final PolicyParser parser;
    private final Set<String> importing = ConcurrentHashMap.newKeySet();
    private final Set<String> importingContent = ConcurrentHashMap.newKeySet();
    private final LinkedHashMap<String, Snapshot> previews = new LinkedHashMap<>();

    public WebImportService(DocumentService documents, WebSourceMapper sources, PolicyFetcher fetcher, PolicyParser parser) {
        this.documents = documents;
        this.sources = sources;
        this.fetcher = fetcher;
        this.parser = parser;
    }

    public record Preview(String token, String url, String title, String version, String publisher, LocalDate publishedAt,
                          LocalDateTime fetchedAt, String parser, String body, String duplicateTitle,
                          boolean unchanged, boolean replacing, int revision) {}
    public record Confirmation(String token, String title, String version, String publisher, boolean replace, boolean allowDuplicate) {}
    private record Snapshot(long owner, Preview preview, String original, String urlHash, String contentHash,
                            Current current) {}

    public Preview preview(String input, long user) {
        var page = fetcher.fetch(input);
        var now = LocalDateTime.now();
        var article = parser.parse(page.html());
        String urlHash = hash(page.canonical());
        String contentHash = hash(article.body());
        Current current = sources.current(urlHash);
        boolean existing = current != null && !"DELETED".equals(current.status());
        boolean unchanged = existing && current.contentHash().equals(contentHash);
        int revision = current == null ? 1 : current.revision() + (unchanged ? 0 : 1);
        String title = article.title().isBlank() ? URI.create(page.canonical()).getHost() : article.title();
        var p = new Preview(UUID.randomUUID().toString(), page.canonical(),
                unchanged ? current.title() : title, unchanged ? current.version() : "v" + revision,
                article.publisher(), article.publishedAt(), now, article.parser(), article.body(),
                sources.duplicate(contentHash, urlHash), unchanged, existing && !unchanged, revision);
        synchronized (previews) {
            previews.values().removeIf(x -> x.preview.fetchedAt.isBefore(now.minusMinutes(10)));
            if (previews.size() >= 32) previews.pollFirstEntry();
            previews.put(p.token, new Snapshot(user, p, page.original(), urlHash, contentHash, current));
        }
        return p;
    }

    public UploadResult confirm(Confirmation request, long user, String trace) {
        Snapshot snap;
        synchronized (previews) {
            snap = previews.get(request.token);
        }
        if (snap == null || snap.owner != user || snap.preview.fetchedAt.isBefore(LocalDateTime.now().minusMinutes(10)))
            throw invalid("预览已失效，请重新解析网页链接");
        var p = snap.preview;
        String title = field(request.title == null || request.title.isBlank() ? p.title : request.title, 255);
        String version = field(request.version == null || request.version.isBlank() ? p.version : request.version, 32);
        String publisher = field(request.publisher, 128);
        if (p.unchanged) throw conflict("当前网页正文已入库，无需重复导入");
        if (p.replacing && !request.replace) throw invalid("请先确认更新旧版本");
        if (!importing.add(snap.urlHash)) throw conflict("该链接正在导入，请稍后刷新");
        if (!importingContent.add(snap.contentHash)) {
            importing.remove(snap.urlHash);
            throw conflict("相同正文正在导入，请稍后重新预览");
        }
        try {
            if (!Objects.equals(snap.current, sources.current(snap.urlHash))) throw conflict("版本已变化，请重新预览");
            if (p.replacing && !"SUCCESS".equals(snap.current.status())) throw conflict("旧版本状态已变化，请先检查文档列表");
            if (sources.duplicate(snap.contentHash, snap.urlHash) != null && !request.allowDuplicate)
                throw conflict("另一个链接已有相同正文，请重新核对并确认");
            String source = publisher.isBlank() ? URI.create(p.url).getHost() : publisher;
            if (p.publishedAt != null) source += " · " + p.publishedAt;
            var file = new Markdown(("# " + title + "\n\n" + p.body + "\n").getBytes(StandardCharsets.UTF_8));
            var result = documents.upload(file, title, version, source, user, trace, id -> {
                if (snap.current != null && sources.archive(snap.current) != 1)
                    throw conflict("网页版本已被其他人更新");
                sources.insert(new WebSourceMapper.Source(id, snap.original, p.url, snap.urlHash, snap.contentHash,
                        publisher, p.publishedAt, p.fetchedAt, p.parser, p.revision));
            });
            if (result.success()) {
                synchronized (previews) { previews.remove(p.token); }
            }
            return result;
        } finally {
            importingContent.remove(snap.contentHash);
            importing.remove(snap.urlHash);
        }
    }

    public String link(String docId) {
        String url = sources.link(docId);
        if (url == null) throw new ChatException(ErrorCodes.NOT_FOUND, "没有对应的网页来源");
        return fetcher.validate(url).toASCIIString();
    }

    private static ChatException conflict(String message) {
        return new ChatException(ErrorCodes.STATE_CONFLICT, message);
    }

    private static String field(String value, int max) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > max || clean.chars().anyMatch(Character::isISOControl))
            throw invalid("标题、版本或发布单位过长，或包含换行等控制字符");
        return clean;
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Markdown(byte[] data) implements MultipartFile {
        public String getName() { return "file"; }
        public String getOriginalFilename() { return "网页正文.md"; }
        public String getContentType() { return "text/markdown"; }
        public boolean isEmpty() { return data.length == 0; }
        public long getSize() { return data.length; }
        public byte[] getBytes() { return data.clone(); }
        public InputStream getInputStream() { return new ByteArrayInputStream(data); }
        public void transferTo(File file) throws IOException { Files.write(file.toPath(), data); }
    }
}
