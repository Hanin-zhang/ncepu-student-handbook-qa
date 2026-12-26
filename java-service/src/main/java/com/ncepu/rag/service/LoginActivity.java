package com.ncepu.rag.service;

import com.ncepu.rag.mapper.SysUserMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Service
public class LoginActivity {
    private final WritePool writes;
    private final SysUserMapper mapper;

    public LoginActivity(SysUserMapper mapper, @Value("${BACKGROUND_WRITE_THREADS:2}") int threads,
                         @Value("${BACKGROUND_WRITE_QUEUE_CAPACITY:1000}") int size) {
        this.mapper = mapper;
        writes = new WritePool("login-activity", threads, size);
    }

    public void record(long userId) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        writes.submit(() -> mapper.recordLogin(userId, now));
    }

    @Scheduled(fixedDelay = 60000) void metrics() { writes.metrics(); }
    @PreDestroy void stop() { writes.close(); }
}
