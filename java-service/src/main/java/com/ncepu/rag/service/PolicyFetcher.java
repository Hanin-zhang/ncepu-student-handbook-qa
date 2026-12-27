package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

@Component
public class PolicyFetcher {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Pattern META_CHARSET = Pattern.compile(
            "(?i)<meta\\s+[^>]{0,256}?charset\\s*=\\s*['\"]?([a-z0-9._-]+)");
    private final Semaphore slots = new Semaphore(2);
    private final OkHttpClient client;

    public PolicyFetcher() {
        this(new OkHttpClient.Builder());
    }

    PolicyFetcher(OkHttpClient.Builder builder) {
        client = builder.proxy(Proxy.NO_PROXY)
                .dns(PolicyFetcher::resolve)
                // 仅发 GET，允许在同一次调用超时内尝试同一域名的其他已校验地址。
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true)
                .connectTimeout(Duration.ofSeconds(4)).readTimeout(Duration.ofSeconds(6))
                .callTimeout(Duration.ofSeconds(10)).build();
    }

    static ChatException invalid(String message) {
        return new ChatException(ErrorCodes.PARAM_INVALID, message);
    }

    URI validate(String value) {
        if (value == null || value.length() > 2048 || value.isBlank()) throw invalid("请填写单个网页链接");
        try {
            URI uri = URI.create(value.strip().split("#", -1)[0]);
            String authority = uri.getRawAuthority();
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || authority == null || authority.contains("@") || authority.contains("%"))
                throw invalid("仅支持不含账号密码的公开 HTTP 或 HTTPS 网页");
            // 用与实际请求相同的解析器规范化国际化域名和端口。不能只依赖 DNS 回调检查 IP 字面量。
            var url = okhttp3.HttpUrl.get(uri.toString());
            String host = url.host().toLowerCase(Locale.ROOT);
            if (url.port() != (url.isHttps() ? 443 : 80))
                throw invalid("仅支持 HTTP 和 HTTPS 默认端口");
            if (host.contains(":") || host.matches("[0-9.]+")) {
                InetAddress ip = InetAddress.getByName(host);
                if (!publicAddress(ip) || (!host.contains(":") && !ip.getHostAddress().equals(host)))
                    throw invalid("请使用公网网页地址");
            } else {
                String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
                if (!name.contains(".") || name.endsWith(".localhost") || name.endsWith(".local")
                        || name.endsWith(".internal") || name.endsWith(".home.arpa"))
                    throw invalid("请使用公网网页地址");
            }
            URI result = url.uri();
            if (result.toASCIIString().length() > 2048) throw invalid("网页链接过长");
            return result;
        } catch (IllegalArgumentException | UnknownHostException e) {
            throw invalid("网页链接格式有误");
        }
    }

    // 仅允许公网单播，排除 IPv6 特殊用途、文档和 6to4 网段。
    static boolean publicAddress(InetAddress ip) {
        byte[] b = ip.getAddress();
        if (b.length == 4) return publicV4(ip);
        int first = (b[0] & 255) << 8 | (b[1] & 255);
        int next = (b[2] & 255) << 8 | (b[3] & 255);
        return (first & 0xe000) == 0x2000 && first != 0x2002
                && !(first == 0x2001 && (next < 0x200 || next == 0x0db8))
                && !(first == 0x3fff && next < 0x1000);
    }

    static boolean publicV4(InetAddress ip) {
        byte[] bytes = ip.getAddress();
        if (bytes.length != 4 || ip.isSiteLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isMulticastAddress() || ip.isAnyLocalAddress()) return false;
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                && !ip.getHostAddress().equals("168.63.129.16")
                && !(a == 192 && (b == 0 && (c == 0 || c == 2) || b == 88 && c == 99))
                && !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
                && !(a == 203 && b == 0 && c == 113);
    }

    static List<InetAddress> resolve(String host) throws UnknownHostException {
        // 将实际校验过的地址交给 OkHttp，避免校验和连接分别解析域名。
        var addresses = Arrays.asList(InetAddress.getAllByName(host));
        if (addresses.isEmpty() || !addresses.stream().allMatch(PolicyFetcher::publicAddress))
            throw new UnknownHostException("无可用公网地址");
        return addresses;
    }

    public record Page(String original, String canonical, String html) {}

    private static String decode(byte[] bytes, Charset charset) {
        // 部分老站只在 HTML 头部声明 GBK。无法解码时让管理员改用文件上传，避免乱码被索引。
        try {
            if (charset == null) {
                String head = new String(bytes, 0, Math.min(4096, bytes.length), StandardCharsets.ISO_8859_1);
                var match = META_CHARSET.matcher(head);
                charset = match.find() ? Charset.forName(match.group(1)) : StandardCharsets.UTF_8;
            }
            return charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException | IllegalArgumentException e) {
            throw invalid("网页编码无法识别，请改用文件上传");
        }
    }

    public Page fetch(String input) {
        URI original = validate(input);
        URI current = original;
        if (!slots.tryAcquire()) throw invalid("正在抓取其他页面，请稍后重试");
        try {
            for (int hop = 0; hop <= 3; hop++) {
                var request = new Request.Builder().url(current.toASCIIString()).header("Accept", "text/html, application/xhtml+xml")
                        .header("User-Agent", "NCEPU-Policy-Importer/1.0").build();
                try (var response = client.newCall(request).execute()) {
                    if (response.isRedirect()) {
                        String target = response.header("Location");
                        if (target == null) throw invalid("网页跳转地址为空");
                        var next = request.url().resolve(target);
                        if (next == null) throw invalid("网页跳转地址无效");
                        current = validate(next.toString());
                        continue;
                    }
                    if (response.code() != 200) throw invalid("网站返回 HTTP " + response.code() + "，请核对链接");
                    var body = response.body();
                    var type = body == null ? null : body.contentType();
                    if (type == null || !((type.type().equals("text") && type.subtype().equals("html"))
                            || (type.type().equals("application") && type.subtype().equals("xhtml+xml"))))
                        throw invalid("只支持公开的静态 HTML 正文页");
                    if (body.contentLength() > MAX_BYTES) throw invalid("网页超过 2 MB");
                    byte[] bytes = body.byteStream().readNBytes(MAX_BYTES + 1);
                    if (bytes.length > MAX_BYTES) throw invalid("网页超过 2 MB");
                    return new Page(original.toASCIIString(), current.toASCIIString(), decode(bytes, type.charset()));
                }
            }
            throw invalid("网页跳转次数超过上限");
        } catch (UnknownHostException e) {
            throw invalid("未能解析到可访问的公网地址，请检查网站域名");
        } catch (InterruptedIOException e) {
            throw invalid("网页读取超时，请稍后重试");
        } catch (IOException | IllegalArgumentException e) {
            throw invalid("无法读取网页，请检查页面是否公开、证书有效或稍后重试");
        } finally {
            slots.release();
        }
    }
}
