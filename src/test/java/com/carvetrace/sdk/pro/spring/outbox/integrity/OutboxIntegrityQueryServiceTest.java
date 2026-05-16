/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import com.carvetrace.sdk.pro.spring.outbox.OutboxRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class OutboxIntegrityQueryServiceTest {

    private static OutboxEntry entry(long id, OutboxEntry.Status status, Instant createdAt) {
        OutboxEntry e = new OutboxEntry("payments", "x".getBytes(), "t");
        e.setId(id);
        e.setStatus(status);
        e.setCreatedAt(createdAt);
        return e;
    }

    @Test
    void counts_each_status_independently() {
        OutboxRepository repo = Mockito.mock(OutboxRepository.class);
        when(repo.countByStatus(OutboxEntry.Status.PENDING)).thenReturn(3L);
        when(repo.countByStatus(OutboxEntry.Status.PUBLISHING)).thenReturn(1L);
        when(repo.countByStatus(OutboxEntry.Status.PUBLISHED)).thenReturn(100L);
        when(repo.countByStatus(OutboxEntry.Status.FAILED)).thenReturn(2L);
        when(repo.countByStatus(OutboxEntry.Status.TAMPERED)).thenReturn(0L);
        when(repo.findAll()).thenReturn(List.of());
        OutboxIntegrityStats r = new OutboxIntegrityQueryService(repo).snapshot();
        assertThat(r.countsByStatus().get(OutboxEntry.Status.PENDING)).isEqualTo(3L);
        assertThat(r.countsByStatus().get(OutboxEntry.Status.PUBLISHED)).isEqualTo(100L);
        assertThat(r.countsByStatus().get(OutboxEntry.Status.TAMPERED)).isEqualTo(0L);
        assertThat(r.total()).isEqualTo(106L);
        assertThat(r.tamperedLast24h()).isEqualTo(0L);
        assertThat(r.lastTamperedAt()).isNull();
    }

    @Test
    void surfaces_tampered_count_and_last_timestamp() {
        OutboxRepository repo = Mockito.mock(OutboxRepository.class);
        for (OutboxEntry.Status s : OutboxEntry.Status.values()) {
            when(repo.countByStatus(s))
                    .thenReturn(s == OutboxEntry.Status.TAMPERED ? 2L : 0L);
        }
        Instant now = Instant.now();
        Instant fresh = now.minus(Duration.ofHours(2));
        Instant stale = now.minus(Duration.ofDays(3));
        when(repo.findAll())
                .thenReturn(
                        List.of(
                                entry(1L, OutboxEntry.Status.TAMPERED, fresh),
                                entry(2L, OutboxEntry.Status.TAMPERED, stale)));
        OutboxIntegrityStats r = new OutboxIntegrityQueryService(repo).snapshot();
        assertThat(r.countsByStatus().get(OutboxEntry.Status.TAMPERED)).isEqualTo(2L);
        assertThat(r.tamperedLast24h()).isEqualTo(1L);
        assertThat(r.lastTamperedAt()).isEqualTo(fresh);
    }
}
