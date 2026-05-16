/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

class ChainIntegritySchedulerTest {

    @Test
    void runOnceUpdatesLastResult() {
        ChainIntegrityChecker checker = mock(ChainIntegrityChecker.class);
        IntegrityCheckResult expected =
                IntegrityCheckResult.pass(42L, Duration.ofMillis(1), Instant.now());
        when(checker.check()).thenReturn(expected);
        ChainIntegrityScheduler scheduler =
                new ChainIntegrityScheduler(
                        checker,
                        CarveIntegrityProperties.defaults(),
                        mock(ConfigurableApplicationContext.class));
        IntegrityCheckResult r = scheduler.runOnce();
        assertThat(r).isEqualTo(expected);
        assertThat(scheduler.lastResult()).isEqualTo(expected);
    }

    @Test
    void failFastClosesApplicationContext() {
        ChainIntegrityChecker checker = mock(ChainIntegrityChecker.class);
        IntegrityCheckResult fail =
                IntegrityCheckResult.fail(
                        10L, 10L, "hash mismatch", Duration.ofMillis(1), Instant.now());
        when(checker.check()).thenReturn(fail);
        ConfigurableApplicationContext ctx = mock(ConfigurableApplicationContext.class);
        CarveIntegrityProperties props =
                new CarveIntegrityProperties(true, 600_000L, true, true);
        ChainIntegrityScheduler scheduler = new ChainIntegrityScheduler(checker, props, ctx);
        scheduler.runOnce();
        verify(ctx).close();
    }

    @Test
    void failWithoutFailFastKeepsContextOpen() {
        ChainIntegrityChecker checker = mock(ChainIntegrityChecker.class);
        IntegrityCheckResult fail =
                IntegrityCheckResult.fail(
                        10L, 10L, "hash mismatch", Duration.ofMillis(1), Instant.now());
        when(checker.check()).thenReturn(fail);
        ConfigurableApplicationContext ctx = mock(ConfigurableApplicationContext.class);
        ChainIntegrityScheduler scheduler =
                new ChainIntegrityScheduler(checker, CarveIntegrityProperties.defaults(), ctx);
        scheduler.runOnce();
        // Default fail-fast=false : context.close MUST NOT be called.
        org.mockito.Mockito.verify(ctx, org.mockito.Mockito.never()).close();
    }

    @Test
    void afterPropertiesSetSchedulesPeriodicCheck() throws Exception {
        ChainIntegrityChecker checker = mock(ChainIntegrityChecker.class);
        when(checker.check())
                .thenReturn(
                        IntegrityCheckResult.pass(
                                0L, Duration.ofMillis(1), Instant.now()));
        ConfigurableApplicationContext ctx = mock(ConfigurableApplicationContext.class);
        // 1-second interval — survives the assertion delay below.
        CarveIntegrityProperties props =
                new CarveIntegrityProperties(true, 1_000L, true, false);
        ChainIntegrityScheduler scheduler = new ChainIntegrityScheduler(checker, props, ctx);
        scheduler.afterPropertiesSet();
        try {
            // Initial delay is 0 when full-check-on-startup=true ; first tick fires almost
            // immediately.
            Thread.sleep(400);
            verify(checker, atLeastOnce()).check();
        } finally {
            scheduler.destroy();
        }
    }
}
