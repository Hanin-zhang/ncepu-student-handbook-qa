package com.ncepu.rag.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

/** 本地头像的静态映射：/api/avatars/** → avatar.local-dir。 */
@Configuration
@ConditionalOnProperty(name = "avatar.storage", havingValue = "local", matchIfMissing = true)
public class AvatarWebConfig implements WebMvcConfigurer {

    private final String localDir;

    public AvatarWebConfig(@Value("${avatar.local-dir:storage/avatars}") String localDir) {
        this.localDir = localDir;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(localDir).toAbsolutePath().normalize().toUri().toString();
        registry.addResourceHandler("/api/avatars/**").addResourceLocations(location);
    }
}
