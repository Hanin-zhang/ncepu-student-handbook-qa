package com.ncepu.rag.dto;

import java.time.OffsetDateTime;

/** enabled 为当前用户是否受限。豁免时次数为 0，resetAt 为空。 */
public record DailyQuotaView(boolean enabled, int dailyLimit, int usedCount,
                             int remainingCount, OffsetDateTime resetAt) {
}
