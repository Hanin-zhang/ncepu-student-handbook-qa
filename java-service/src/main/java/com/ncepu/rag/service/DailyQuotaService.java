package com.ncepu.rag.service;

import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.DailyQuotaView;
import com.ncepu.rag.mapper.DailyQuotaMapper;
import com.ncepu.rag.security.AuthUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;

@Service
public class DailyQuotaService {
    private final DailyQuotaMapper mapper;
    private final AppProperties.DailyQuota config;
    private final Clock clock;

    @Autowired
    public DailyQuotaService(DailyQuotaMapper mapper, AppProperties props) {
        this(mapper, props.dailyQuota(), Clock.systemUTC());
    }

    DailyQuotaService(DailyQuotaMapper mapper, AppProperties.DailyQuota config, Clock clock) {
        this.mapper = mapper;
        this.config = config;
        this.clock = clock.withZone(config.timezone());
    }

    public DailyQuotaView current(AuthUser user) {
        if (!limited(user)) {
            return new DailyQuotaView(false, 0, 0, 0, null);
        }
        LocalDate day = LocalDate.now(clock);
        Integer used = mapper.used(user.userId(), day);
        return view(day, used == null ? 0 : used);
    }

    /** 和问答两行共用事务。超限直接抛出，后续消息或会话写入失败也会回滚扣次。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public LocalDate reserve(AuthUser user) {
        if (!limited(user)) {
            return null;
        }
        LocalDate day = LocalDate.now(clock);
        mapper.ensureDay(user.userId(), day);
        if (mapper.reserve(user.userId(), day, config.limit()) == 0) {
            // 上限可能在当天调低，已用数不能简单假设为 limit。
            throw new DailyQuotaExceededException(view(day, mapper.used(user.userId(), day)));
        }
        return day;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refund(long assistantId) {
        mapper.refund(assistantId);
    }

    private boolean limited(AuthUser user) {
        return config.enabled() && !(config.adminExempt() && user.roles().contains("ADMIN"));
    }

    private DailyQuotaView view(LocalDate day, int used) {
        return new DailyQuotaView(true, config.limit(), used, Math.max(0, config.limit() - used),
                day.plusDays(1).atStartOfDay(config.timezone()).toOffsetDateTime());
    }
}
