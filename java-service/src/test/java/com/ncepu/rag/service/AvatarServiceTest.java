package com.ncepu.rag.service;

import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.storage.LocalAvatarStorage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 头像上传：类型/大小/魔数三重校验 + 本地落地。 */
class AvatarServiceTest {

    @TempDir
    Path tempDir;

    private AvatarService service() {
        return new AvatarService(
                new LocalAvatarStorage(tempDir.toString(), "local", ""),
                1024, "jpg,jpeg,png,webp");
    }

    /** 最小 PNG 头（8 字节魔数 + 填充），足够过魔数检查。 */
    private byte[] pngBytes(int size) {
        byte[] data = new byte[size];
        data[0] = (byte) 0x89;
        data[1] = 'P';
        data[2] = 'N';
        data[3] = 'G';
        return data;
    }

    @Test
    @DisplayName("合法 PNG → 返回 avatars/{userId}/ 前缀的 key，且文件真的落盘")
    void uploadOk() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", pngBytes(256));

        String key = service().upload(42L, file);

        assertThat(key).startsWith("avatars/42/").endsWith(".png");
        Path saved = tempDir.resolve(key.substring("avatars/".length()));
        assertThat(Files.exists(saved)).isTrue();
    }

    @Test
    @DisplayName("超过大小上限 → 1001")
    void tooLargeRejected() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", pngBytes(2048));
        assertThatThrownBy(() -> service().upload(42L, file))
                .isInstanceOf(AuthException.class).hasMessageContaining("MB");
    }

    @Test
    @DisplayName("扩展名不在白名单 → 1001")
    void badExtensionRejected() {
        MockMultipartFile file = new MockMultipartFile("file", "a.gif", "image/gif", pngBytes(128));
        assertThatThrownBy(() -> service().upload(42L, file))
                .isInstanceOf(AuthException.class).hasMessageContaining("只支持");
    }

    @Test
    @DisplayName("扩展名是 png 但内容不是图片 → 1001（防改名绕过）")
    void fakeImageRejected() {
        byte[] notImage = "hello world, not an image".getBytes();
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", notImage);
        assertThatThrownBy(() -> service().upload(42L, file))
                .isInstanceOf(AuthException.class).hasMessageContaining("不是有效图片");
    }
}
