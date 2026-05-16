/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

/** v0.2.1 — assertions on the outbox Micrometer instrumentation. */
class OutboxSchedulerMetricsTest {

    @Test
    void counters_timer_summary_and_gauge_are_registered() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OutboxRepository repo = mock(OutboxRepository.class);
        when(repo.countByStatus(OutboxEntry.Status.PENDING)).thenReturn(42L);
        when(repo.findByStatus(eq(OutboxEntry.Status.PENDING), any(Pageable.class)))
                .thenReturn(java.util.List.of());
        BiConsumer<OutboxEntry, OutboxRepository> noop = (e, r) -> {};

        new OutboxScheduler(repo, noop, 10, 3, 100L, registry);

        Counter success = registry.find("carvetrace_outbox_published_total")
                .tag("status", "success").counter();
        Counter failure = registry.find("carvetrace_outbox_published_total")
                .tag("status", "failure").counter();
        Timer duration = registry.find("carvetrace_outbox_publish_duration_seconds").timer();
        Gauge pending = registry.find("carvetrace_outbox_pending_count").gauge();

        assertThat(success).as("success counter").isNotNull();
        assertThat(failure).as("failure counter").isNotNull();
        assertThat(duration).as("duration timer").isNotNull();
        assertThat(pending).as("pending gauge").isNotNull();
        assertThat(pending.value()).as("pending gauge reads from repo").isEqualTo(42.0);
    }

    @Test
    void successful_publish_increments_success_and_records_timer() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OutboxRepository repo = mock(OutboxRepository.class);
        when(repo.findByStatus(any(), any())).thenReturn(java.util.List.of());
        BiConsumer<OutboxEntry, OutboxRepository> noop = (e, r) -> {};

        OutboxScheduler scheduler = new OutboxScheduler(repo, noop, 10, 3, 100L, registry);

        OutboxEntry entry = new OutboxEntry();
        entry.setId(1L);
        entry.setCreatedAt(Instant.now().minusSeconds(10));
        entry.setStatus(OutboxEntry.Status.PENDING);

        scheduler.publishOne(entry);

        Counter success = registry.find("carvetrace_outbox_published_total")
                .tag("status", "success").counter();
        assertThat(success.count()).isEqualTo(1.0);

        Timer duration = registry.find("carvetrace_outbox_publish_duration_seconds").timer();
        assertThat(duration.count()).isEqualTo(1L);

        assertThat(entry.getStatus()).isEqualTo(OutboxEntry.Status.PUBLISHED);
    }
}
