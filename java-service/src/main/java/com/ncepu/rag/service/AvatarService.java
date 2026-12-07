package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.storage.AvatarStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 头像上传：校验类型与大小 → 交给存储实现 → 返回 object key。 */
@Service
public class AvatarService {

    private final AvatarStorage storage;
    private final long maxBytes;
    private final List<String> allowedExt;

    public AvatarService(AvatarStorage storage,
                         @Value("${avatar.max-bytes:2097152}") long maxBytes,
                         @Value("${avatar.allowed-ext:jpg,jpeg,png,webp}") String allowedExt) {
        this.storage = storage;
        this.maxBytes = maxBytes;
        this.allowedExt = Arrays.stream(allowedExt.split(","))
                .map(String::trim).map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty()).toList();
    }

    public String upload(long userId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "头像文件不能为空");
        }
        if (file.getSize() > maxBytes) {
            throw new AuthException(ErrorCodes.PARAM_INVALID,
                    "头像不能超过 " + (maxBytes / 1024 / 1024) + " MB");
        }
        String ext = extensionOf(file.getOriginalFilename());
        if (!allowedExt.contains(ext)) {
            throw new AuthException(ErrorCodes.PARAM_INVALID,
                    "头像只支持 " + String.join("/", allowedExt));
        }
        // 不能只看扩展名：真把 .exe 改名成 .jpg 也拦一下（只做魔数粗判，不引图像库）
        try {
            byte[] content = file.getBytes();
            if (!looksLikeImage(content)) {
                throw new AuthException(ErrorCodes.PARAM_INVALID, "文件内容不是有效图片");
            }
            return storage.put(userId, content, ext);
        } catch (IOException ex) {
            throw new AuthException(ErrorCodes.INTERNAL_ERROR, "读取上传文件失败");
        }
    }

    public String publicUrl(String key) {
        return storage.publicUrl(key);
    }

    private String extensionOf(String filename) {
        if (filename == null || !filename.contains(".")) {
            return "";
        }
        return filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    /** JPEG(FFD8FF) / PNG(89504E47) / WEBP(RIFF....WEBP) 三种魔数。 */
    private boolean looksLikeImage(byte[] content) {
        if (content.length < 12) {
            return false;
        }
        boolean jpeg = (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8;
        boolean png = (content[0] & 0xFF) == 0x89 && content[1] == 'P' && content[2] == 'N' && content[3] == 'G';
        boolean webp = content[0] == 'R' && content[1] == 'I' && content[2] == 'F' && content[3] == 'F'
                && content[8] == 'W' && content[9] == 'E' && content[10] == 'B' && content[11] == 'P';
        return jpeg || png || webp;
    }
}
