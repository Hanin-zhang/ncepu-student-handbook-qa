package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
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
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class PolicyFetcher {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Pattern META_CHARSET = Pattern.compile(
            "(?i)<meta\\s+[^>]{0,256}?charset\\s*=\\s*['\"]?([a-z0-9._-]+)");
    private final Set<String> allowed;
    private final Semaphore slots = new Semaphore(2);
    private final OkHttpClient client;

    @Autowired
    public PolicyFetcher(@Value("${POLICY_ALLOWED_HOSTS:www.ncepu.edu.cn,zzzx.ncepu.edu.cn,iei.ncepu.edu.cn,jwc.ncepu.edu.cn,xsc.ncepu.edu.cn}") String hosts) {
        this(hosts, new OkHttpClient.Builder());
    }

    PolicyFetcher(String hosts, OkHttpClient.Builder builder) {
        client = builder.proxy(Proxy.NO_PROXY)
                .dns(PolicyFetcher::resolve)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .connectTimeout(Duration.ofSeconds(4)).readTimeout(Duration.ofSeconds(6))
                .callTimeout(Duration.ofSeconds(10)).build();
        allowed = Arrays.stream(hosts.split(",")).map(String::trim).map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> s.equals("ncepu.edu.cn") || s.endsWith(".ncepu.edu.cn")).collect(Collectors.toSet());
    }

    static ChatException invalid(String message) {
        return new ChatException(ErrorCodes.PARAM_INVALID, message);
    }

    URI validate(String value) {
        if (value == null || value.length() > 2048 || value.isBlank()) throw invalid("请填写单个官网链接");
        try {
            URI uri = URI.create(value.strip().split("#", -1)[0]).normalize();
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || !allowed.contains(host.toLowerCase(Locale.ROOT))) {
                throw invalid("仅支持已配置的华电官网 HTTPS 页面");
            }
            if (uri.getPath().matches("(?i).*\\.(pdf|docx?|xlsx?|zip|rar|png|jpe?g)$")) {
                throw invalid("请使用文件上传，链接导入仅支持网页正文");
            }
            var url = okhttp3.HttpUrl.get(uri.toASCIIString()).uri();
            if (url.toASCIIString().length() > 2048 || !url.getHost().equalsIgnoreCase(host))
                throw invalid("官网链接格式有误或过长");
            return url;
        } catch (IllegalArgumentException e) {
            throw invalid("官网链接格式有误");
        }
    }

    // OkHttp 直接使用本次解析校验后的地址建连。只接受公网 IPv4，避免双栈转换及本机代理。
    static boolean publicV4(InetAddress ip) {
        byte[] bytes = ip.getAddress();
        if (bytes.length != 4 || ip.isSiteLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                || ip.isMulticastAddress() || ip.isAnyLocalAddress()) return false;
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 192 && (b == 0 || b == 88 && c == 99))
                && !(a == 198 && (b == 18 || b == 19 || b == 51 && c == 100))
                && !(a == 203 && b == 0 && c == 113);
    }

    static List<InetAddress> resolve(String host) throws UnknownHostException {
        var addresses = Arrays.stream(InetAddress.getAllByName(host))
                .filter(ip -> ip.getAddress().length == 4).toList();
        if (addresses.isEmpty() || !addresses.stream().allMatch(PolicyFetcher::publicV4))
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
                var request = new Request.Builder().url(current.toASCIIString()).header("Accept", "text/html")
                        .header("User-Agent", "NCEPU-Policy-Importer/1.0").build();
                try (var response = client.newCall(request).execute()) {
                    if (response.isRedirect()) {
                        String target = response.header("Location");
                        if (target == null) throw invalid("网页跳转地址为空");
                        current = validate(current.resolve(target).toString());
                        continue;
                    }
                    if (response.code() != 200) throw invalid("官网返回 HTTP " + response.code() + "，请核对链接");
                    var body = response.body();
                    var type = body == null ? null : body.contentType();
                    if (type == null || !"text".equals(type.type()) || !"html".equals(type.subtype()))
                        throw invalid("只支持公开的静态 HTML 正文页");
                    if (body.contentLength() > MAX_BYTES) throw invalid("网页超过 2 MB");
                    byte[] bytes = body.byteStream().readNBytes(MAX_BYTES + 1);
                    if (bytes.length > MAX_BYTES) throw invalid("网页超过 2 MB");
                    return new Page(original.toASCIIString(), current.toASCIIString(), decode(bytes, type.charset()));
                }
            }
            throw invalid("官网跳转次数超过上限");
        } catch (IOException | IllegalArgumentException e) {
            throw invalid("无法读取官网，请检查页面是否公开、证书有效或稍后重试");
        } finally {
            slots.release();
        }
    }
}
