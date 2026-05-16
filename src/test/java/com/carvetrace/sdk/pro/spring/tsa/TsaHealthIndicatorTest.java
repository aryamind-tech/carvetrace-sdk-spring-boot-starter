/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

class TsaHealthIndicatorTest {

    private static CarveTsaProperties.FailurePolicy policy() {
        return new CarveTsaProperties.FailurePolicy(
                5, Duration.ofHours(1), CarveTsaProperties.OnEscalation.WARN);
    }

    @Test
    void up_when_no_failures_and_recent_success() {
        CarveTsaAutoConfiguration.TsaAnchorScheduler s =
                mock(CarveTsaAutoConfiguration.TsaAnchorScheduler.class);
        when(s.consecutiveFailures()).thenReturn(0);
        when(s.lastSuccessfulAnchorAt()).thenReturn(Instant.now().minusSeconds(60));
        when(s.failurePolicy()).thenReturn(policy());
        Health h = new TsaHealthIndicator(s).health();
        assertThat(h.getStatus()).isEqualTo(Status.UP);
        assertThat(h.getDetails()).containsKey("consecutiveFailures");
        assertThat(h.getDetails()).containsKey("gapSeconds");
    }

    @Test
    void up_when_no_failures_and_no_anchor_yet() {
        // Fresh boot — no anchor ever succeeded — still UP because the gap can't be exceeded
        // until at least one anchor has been written. Operators see the gauge instead.
        CarveTsaAutoConfiguration.TsaAnchorScheduler s =
                mock(CarveTsaAutoConfiguration.TsaAnchorScheduler.class);
        when(s.consecutiveFailures()).thenReturn(0);
        when(s.lastSuccessfulAnchorAt()).thenReturn(null);
        when(s.failurePolicy()).thenReturn(policy());
        Health h = new TsaHealthIndicator(s).health();
        assertThat(h.getStatus()).isEqualTo(Status.UP);
        assertThat(h.getDetails().get("lastSuccessfulAnchorAt")).isEqualTo("never");
    }

    @Test
    void out_of_service_when_failures_but_under_threshold() {
        CarveTsaAutoConfiguration.TsaAnchorScheduler s =
                mock(CarveTsaAutoConfiguration.TsaAnchorScheduler.class);
        when(s.consecutiveFailures()).thenReturn(2);
        when(s.lastSuccessfulAnchorAt()).thenReturn(Instant.now().minusSeconds(60));
        when(s.failurePolicy()).thenReturn(policy());
        Health h = new TsaHealthIndicator(s).health();
        assertThat(h.getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(h.getDetails().get("consecutiveFailures")).isEqualTo(2);
    }

    @Test
    void down_when_consecutive_failures_threshold_crossed() {
        CarveTsaAutoConfiguration.TsaAnchorScheduler s =
                mock(CarveTsaAutoConfiguration.TsaAnchorScheduler.class);
        when(s.consecutiveFailures()).thenReturn(5);
        when(s.lastSuccessfulAnchorAt()).thenReturn(Instant.now().minusSeconds(60));
        when(s.failurePolicy()).thenReturn(policy());
        Health h = new TsaHealthIndicator(s).health();
        assertThat(h.getStatus()).isEqualTo(Status.DOWN);
    }

    @Test
    void down_when_gap_threshold_exceeded() {
        CarveTsaAutoConfiguration.TsaAnchorScheduler s =
                mock(CarveTsaAutoConfiguration.TsaAnchorScheduler.class);
        when(s.consecutiveFailures()).thenReturn(0);
        when(s.lastSuccessfulAnchorAt()).thenReturn(Instant.now().minusSeconds(3_600 + 60));
        when(s.failurePolicy()).thenReturn(policy());
        Health h = new TsaHealthIndicator(s).health();
        assertThat(h.getStatus()).isEqualTo(Status.DOWN);
        long gap = ((Number) h.getDetails().get("gapSeconds")).longValue();
        assertThat(gap).isGreaterThan(3_600L);
    }
}
