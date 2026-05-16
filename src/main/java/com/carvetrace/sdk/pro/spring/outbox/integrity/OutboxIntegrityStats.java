/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/**
 * v0.2.x — operator-facing snapshot of the outbox-integrity surface. Counts per
 * {@link OutboxEntry.Status} + last TAMPERED timestamp + the last-24h breakdown. The DTO
 * lives in the same module as the rest of the outbox-integrity machinery so callers can
 * consume it without pulling additional dependencies.
 */
public record OutboxIntegrityStats(
        Map<OutboxEntry.Status, Long> countsByStatus,
        long total,
        long tamperedLast24h,
        Instant lastTamperedAt) {

    public static OutboxIntegrityStats empty() {
        return new OutboxIntegrityStats(emptyCounts(), 0L, 0L, null);
    }

    public static Map<OutboxEntry.Status, Long> emptyCounts() {
        EnumMap<OutboxEntry.Status, Long> m = new EnumMap<>(OutboxEntry.Status.class);
        for (OutboxEntry.Status s : OutboxEntry.Status.values()) m.put(s, 0L);
        return m;
    }
}
