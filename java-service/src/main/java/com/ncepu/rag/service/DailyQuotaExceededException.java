package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.DailyQuotaView;

public class DailyQuotaExceededException extends ChatException {
    private final DailyQuotaView quota;

    public DailyQuotaExceededException(DailyQuotaView quota) {
        super(ErrorCodes.DAILY_QUOTA_EXHAUSTED, "今日提问次数已用完");
        this.quota = quota;
    }

    public DailyQuotaView quota() {
        return quota;
    }
}
