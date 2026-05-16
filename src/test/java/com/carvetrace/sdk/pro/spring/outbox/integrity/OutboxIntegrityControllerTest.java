/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.sdk.pro.spring.outbox.OutboxEntry;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class OutboxIntegrityControllerTest {

    @Test
    void controller_returns_snapshot_from_service() {
        OutboxIntegrityQueryService service = Mockito.mock(OutboxIntegrityQueryService.class);
        Map<OutboxEntry.Status, Long> counts = new EnumMap<>(OutboxEntry.Status.class);
        counts.put(OutboxEntry.Status.PENDING, 0L);
        counts.put(OutboxEntry.Status.PUBLISHING, 0L);
        counts.put(OutboxEntry.Status.PUBLISHED, 42L);
        counts.put(OutboxEntry.Status.FAILED, 1L);
        counts.put(OutboxEntry.Status.TAMPERED, 3L);
        Instant when = Instant.parse("2026-05-16T14:00:00Z");
        Mockito.when(service.snapshot())
                .thenReturn(new OutboxIntegrityStats(counts, 46L, 3L, when));
        OutboxIntegrityController c = new OutboxIntegrityController(service);
        OutboxIntegrityStats r = c.integrity();
        assertThat(r.total()).isEqualTo(46L);
        assertThat(r.countsByStatus().get(OutboxEntry.Status.TAMPERED)).isEqualTo(3L);
        assertThat(r.tamperedLast24h()).isEqualTo(3L);
        assertThat(r.lastTamperedAt()).isEqualTo(when);
    }
}
