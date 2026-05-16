/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import com.carvetrace.sdk.pro.spring.outbox.OutboxRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/**
 * Reads {@link OutboxIntegrityStats} from the {@link OutboxRepository}. Plain POJO — no Spring Web
 * dependency — so applications can consume it from any surface (REST controller, CLI, scheduled
 * audit job).
 */
public class OutboxIntegrityQueryService {

    private final OutboxRepository repository;

    public OutboxIntegrityQueryService(OutboxRepository repository) {
        this.repository = repository;
    }

    /** Snapshot the current counts + last-TAMPERED time + last-24h tampered count. */
    public OutboxIntegrityStats snapshot() {
        Map<OutboxEntry.Status, Long> counts = new EnumMap<>(OutboxEntry.Status.class);
        long total = 0L;
        for (OutboxEntry.Status s : OutboxEntry.Status.values()) {
            long c = repository.countByStatus(s);
            counts.put(s, c);
            total += c;
        }
        // last-24h tampered : O(N_tampered) ; usually tiny because TAMPERED is a terminal status.
        Instant cutoff = Instant.now().minus(Duration.ofHours(24));
        Instant lastTamperedAt = null;
        long tamperedLast24h = 0L;
        // findAll is acceptable here only because tampered rows are expected to be rare.
        // Production deployments with > 1000 tampered rows have a much bigger problem.
        for (OutboxEntry entry : repository.findAll()) {
            if (entry.getStatus() != OutboxEntry.Status.TAMPERED) continue;
            Instant when = entry.getCreatedAt();
            if (when != null) {
                if (lastTamperedAt == null || when.isAfter(lastTamperedAt)) lastTamperedAt = when;
                if (!when.isBefore(cutoff)) tamperedLast24h++;
            }
        }
        return new OutboxIntegrityStats(counts, total, tamperedLast24h, lastTamperedAt);
    }
}
