package com.ncepu.rag.config;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.entity.ChatRole;
import com.ncepu.rag.mapper.ChatMessageMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时清理僵尸 PENDING（P09）。
 *
 * <p>进程被 {@code kill -9} 或收尾失败时，ASSISTANT 行会停在 PENDING；同一条 trace
 * 的重试会一直 409。启动时把超过阈值的 PENDING 置 ERROR，给重试让路。
 *
 * <p>两个刻意的选择：
 * <ul>
 *   <li><b>异步执行</b>（虚拟线程）：数据库不可用时，同步执行会阻塞启动最多
 *       {@code hikari.connection-timeout}；异步只留一条 WARN，不拖慢服务。</li>
 *   <li><b>失败不抛</b>：清理是运维兜底，不是启动前置条件。</li>
 * </ul>
 *
 * <p>只清 ASSISTANT 行：USER 行插入时就是 OK，不存在僵尸。
 */
@Component
public class ChatPendingSweeper implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ChatPendingSweeper.class);

    private final ChatMessageMapper messageMapper;
    private final AppProperties props;

    public ChatPendingSweeper(ChatMessageMapper messageMapper, AppProperties props) {
        this.messageMapper = messageMapper;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        Thread.ofVirtual().name("chat-pending-sweeper").start(this::sweep);
    }

    void sweep() {
        int minutes = props.chat().pendingStaleMinutes();
        try {
            // minutes 来自 @Min(1) 的配置，拼进 SQL 不存在注入面；
            // 用 NOW(3) 而不是 Java 时间，避免 JVM 与 DB 时区不一致误杀新记录。
            int affected = messageMapper.update(null, Wrappers.<ChatMessage>update()
                    .eq("role", ChatRole.ASSISTANT.name())
                    .eq("status", ChatMessageStatus.PENDING.name())
                    .apply("created_at < DATE_SUB(NOW(3), INTERVAL " + minutes + " MINUTE)")
                    .set("status", ChatMessageStatus.ERROR.name()));

            if (affected > 0) {
                log.warn("启动清理僵尸 PENDING {} 条（阈值 {} 分钟）", affected, minutes);
            }
        } catch (RuntimeException exc) {
            // 无库/库未就绪：只提示，不影响服务启动。
            log.warn("启动清理僵尸 PENDING 失败（忽略）：{}", exc.toString());
        }
    }
}
