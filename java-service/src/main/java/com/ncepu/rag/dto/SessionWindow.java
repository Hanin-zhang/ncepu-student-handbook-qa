package com.ncepu.rag.dto;

import java.util.List;

public record SessionWindow(List<SessionSummary> pinnedItems, List<SessionSummary> items,
                            String nextCursor, boolean hasMore) {}
