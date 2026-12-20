package com.ncepu.rag.service;

import com.ncepu.rag.config.AppProperties.DailyQuota;
import com.ncepu.rag.dto.DailyQuotaView;
import com.ncepu.rag.mapper.DailyQuotaMapper;
import com.ncepu.rag.security.AuthUser;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DailyQuotaServiceTest {
    private final DailyQuotaMapper mapper = mock(DailyQuotaMapper.class);
    private final AuthUser student = new AuthUser(1L, "s", "s", List.of("STUDENT"));
    private final AuthUser admin = new AuthUser(2L, "a", "a", List.of("ADMIN", "STUDENT"));
    private final ZoneId zone = ZoneId.of("Asia/Shanghai");
    private final DailyQuota defaults = new DailyQuota(true, 30, zone, true);
    private final Clock before = Clock.fixed(Instant.parse("2026-02-28T15:59:59Z"), ZoneOffset.UTC);

    @Test
    void changesDayAtShanghaiMidnightWithoutResetJob() {
        LocalDate day = LocalDate.of(2026, 2, 28);
        when(mapper.used(1, day)).thenReturn(30);
        var service = new DailyQuotaService(mapper, defaults, before);
        var reset = OffsetDateTime.parse("2026-03-01T00:00:00+08:00");
        assertThat(service.current(student)).isEqualTo(new DailyQuotaView(true, 30, 30, 0, reset));
        var next = new DailyQuotaService(mapper, defaults, Clock.fixed(reset.toInstant(), ZoneOffset.UTC));
        assertThat(next.current(student)).isEqualTo(new DailyQuotaView(true, 30, 0, 30, reset.plusDays(1)));
    }

    @Test
    void disabledAndExemptDoNotReadOrWriteCounters() {
        var off = new DailyQuotaService(mapper, new DailyQuota(false, 30, zone, false), before);
        var on = new DailyQuotaService(mapper, defaults, before);
        assertThat(off.current(student).enabled()).isFalse();
        assertThat(off.reserve(student)).isNull();
        assertThat(on.current(admin).enabled()).isFalse();
        assertThat(on.reserve(admin)).isNull();
        verifyNoInteractions(mapper);
    }

    @Test
    void adminCanBeLimitedAndLowerLimitPreservesActualUsage() {
        var service = new DailyQuotaService(mapper, new DailyQuota(true, 3, zone, false), before);
        LocalDate day = LocalDate.of(2026, 2, 28);
        when(mapper.used(2, day)).thenReturn(7);
        assertThatThrownBy(() -> service.reserve(admin))
                .isInstanceOfSatisfying(DailyQuotaExceededException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(4002);
                    assertThat(ex.quota().usedCount()).isEqualTo(7);
                    assertThat(ex.quota().remainingCount()).isZero();
                });
        when(mapper.reserve(2, day, 3)).thenReturn(1);
        assertThat(service.reserve(admin)).isEqualTo(day);
    }
}
