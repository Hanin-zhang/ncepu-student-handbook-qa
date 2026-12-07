package com.ncepu.rag.storage;

/** 头像存储抽象：一期支持本地目录，配置 OSS 后切到对象存储。 */
public interface AvatarStorage {

    /**
     * 写入头像，返回 object key（形如 {@code avatars/42/xxx.jpg}）。
     * key 是唯一的公开标识，数据库只存它，不存 URL。
     */
    String put(long userId, byte[] content, String ext);

    /** 由 key 生成可展示的 URL（本地→静态路径；OSS→公共域名或签名）。 */
    String publicUrl(String key);
}
