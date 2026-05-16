/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.carvetrace.protocol.report.proto.TsaAnchor;
import com.carvetrace.verify.tsa.TsaAnchorService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;

class TsaAnchorSchedulerHardenTest {

    private static final ApplicationEventPublisher NO_OP =
            new ApplicationEventPublisher() {
                @Override
                public void publishEvent(ApplicationEvent event) {}

                @Override
                public void publishEvent(Object event) {}
            };

    private static CarveTsaProperties props(
            int maxFailures, Duration gap, CarveTsaProperties.OnEscalation policy) {
        return new CarveTsaProperties(
                true,
                Duration.ofMinutes(10),
                null,
                List.of(),
                new CarveTsaProperties.FailurePolicy(maxFailures, gap, policy),
                null);
    }

    @Test
    void single_failure_does_not_escalate() throws Exception {
        TsaAnchorService service = mock(TsaAnchorService.class);
        doThrow(new RuntimeException("TSA down")).when(service).anchor();
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        AtomicReference<Object> ev = new AtomicReference<>();
        ApplicationEventPublisher events =
                new ApplicationEventPublisher() {
                    @Override
                    public void publishEvent(ApplicationEvent event) {
                        ev.set(event);
                    }

                    @Override
                    public void publishEvent(Object event) {
                        ev.set(event);
                    }
                };
        CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler =
                new CarveTsaAutoConfiguration.TsaAnchorScheduler(
                        service,
                        props(5, Duration.ofHours(1), CarveTsaProperties.OnEscalation.WARN),
                        mr,
                        events,
                        null);
        scheduler.tick();
        assertThat(ev.get()).as("no escalation after single failure").isNull();
        assertThat(mr.find("carvetrace_tsa_anchor_consecutive_failures").gauge().value())
                .isEqualTo(1.0);
    }

    @Test
    void escalates_after_max_consecutive_failures() throws Exception {
        TsaAnchorService service = mock(TsaAnchorService.class);
        doThrow(new RuntimeException("TSA down")).when(service).anchor();
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        AtomicReference<Object> ev = new AtomicReference<>();
        ApplicationEventPublisher events =
                new ApplicationEventPublisher() {
                    @Override
                    public void publishEvent(ApplicationEvent event) {
                        ev.set(event);
                    }

                    @Override
                    public void publishEvent(Object event) {
                        ev.set(event);
                    }
                };
        CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler =
                new CarveTsaAutoConfiguration.TsaAnchorScheduler(
                        service,
                        props(3, Duration.ofHours(1), CarveTsaProperties.OnEscalation.WARN),
                        mr,
                        events,
                        null);
        scheduler.tick();
        scheduler.tick();
        scheduler.tick();
        assertThat(ev.get())
                .as("escalation published after threshold")
                .isInstanceOf(TsaAnchorEscalationEvent.class);
        TsaAnchorEscalationEvent escal = (TsaAnchorEscalationEvent) ev.get();
        assertThat(escal.reason()).isEqualTo(TsaAnchorEscalationEvent.Reason.CONSECUTIVE_FAILURES);
        assertThat(escal.consecutiveFailures()).isEqualTo(3);
        assertThat(
                        mr.find("carvetrace_tsa_anchor_escalation_total")
                                .tag("reason", "consecutive_failures")
                                .counter()
                                .count())
                .isEqualTo(1.0);
    }

    @Test
    void success_resets_consecutive_failures_counter() throws Exception {
        TsaAnchor stub = TsaAnchor.newBuilder().build();
        TsaAnchorService service = mock(TsaAnchorService.class);
        when(service.anchor()).thenThrow(new RuntimeException("down")).thenReturn(stub);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler =
                new CarveTsaAutoConfiguration.TsaAnchorScheduler(
                        service,
                        props(5, Duration.ofHours(1), CarveTsaProperties.OnEscalation.WARN),
                        mr,
                        NO_OP,
                        null);
        scheduler.tick();
        assertThat(mr.find("carvetrace_tsa_anchor_consecutive_failures").gauge().value())
                .isEqualTo(1.0);
        scheduler.tick();
        assertThat(mr.find("carvetrace_tsa_anchor_consecutive_failures").gauge().value())
                .isEqualTo(0.0);
    }

    @Test
    void halt_mode_closes_application_context_on_escalation() throws Exception {
        TsaAnchorService service = mock(TsaAnchorService.class);
        doThrow(new RuntimeException("TSA down")).when(service).anchor();
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ConfigurableApplicationContext ctx = mock(ConfigurableApplicationContext.class);
        CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler =
                new CarveTsaAutoConfiguration.TsaAnchorScheduler(
                        service,
                        props(2, Duration.ofHours(1), CarveTsaProperties.OnEscalation.HALT),
                        mr,
                        NO_OP,
                        ctx);
        scheduler.tick();
        verify(ctx, never()).close();
        scheduler.tick();
        verify(ctx).close();
    }

    @Test
    void warn_mode_does_not_close_application_context() throws Exception {
        TsaAnchorService service = mock(TsaAnchorService.class);
        doThrow(new RuntimeException("TSA down")).when(service).anchor();
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ConfigurableApplicationContext ctx = mock(ConfigurableApplicationContext.class);
        CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler =
                new CarveTsaAutoConfiguration.TsaAnchorScheduler(
                        service,
                        props(1, Duration.ofHours(1), CarveTsaProperties.OnEscalation.WARN),
                        mr,
                        NO_OP,
                        ctx);
        scheduler.tick();
        verify(ctx, never()).close();
    }
}
