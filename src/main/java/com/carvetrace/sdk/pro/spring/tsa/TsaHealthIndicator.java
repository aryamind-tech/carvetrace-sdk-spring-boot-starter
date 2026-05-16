/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * Spring Actuator health indicator over the TSA anchor scheduler state. Exposed at
 * {@code /actuator/health/tsa} when actuator is wired.
 *
 * <p>States :
 *
 * <ul>
 *   <li>{@code UP} — {@code consecutiveFailures == 0} AND the gap since the last success is
 *       below the configured {@code gapAlertThreshold}.
 *   <li>{@code OUT_OF_SERVICE} — there have been failures but the threshold has not been
 *       crossed yet. Spring renders this as "degraded".
 *   <li>{@code DOWN} — {@code consecutiveFailures} crossed the threshold OR the gap since the
 *       last success exceeded the threshold.
 * </ul>
 *
 * <p>Details payload : {@code consecutiveFailures}, {@code lastSuccessfulAnchorAt},
 * {@code gapSeconds}, {@code maxConsecutiveFailures}, {@code gapAlertThresholdSeconds}.
 */
public class TsaHealthIndicator implements HealthIndicator {

    private final CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler;

    public TsaHealthIndicator(CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @Override
    public Health health() {
        int failures = scheduler.consecutiveFailures();
        Instant lastSuccess = scheduler.lastSuccessfulAnchorAt();
        CarveTsaProperties.FailurePolicy policy = scheduler.failurePolicy();
        int maxFailures = policy.maxConsecutiveFailures();
        Duration threshold = policy.gapAlertThreshold();
        long gapSeconds =
                lastSuccess == null
                        ? -1L
                        : Math.max(0L, Duration.between(lastSuccess, Instant.now()).getSeconds());
        boolean gapExceeded =
                lastSuccess != null
                        && Duration.between(lastSuccess, Instant.now()).compareTo(threshold) > 0;
        Health.Builder b;
        if (failures == 0 && (lastSuccess == null || !gapExceeded)) {
            b = Health.up();
        } else if (failures >= maxFailures || gapExceeded) {
            b = Health.down();
        } else {
            b = Health.outOfService();
        }
        // Health.Builder.withDetail rejects null values ; use the sentinel "never" pre-first-anchor.
        return b.withDetail("consecutiveFailures", failures)
                .withDetail(
                        "lastSuccessfulAnchorAt",
                        lastSuccess == null ? "never" : lastSuccess.toString())
                .withDetail("gapSeconds", gapSeconds)
                .withDetail("maxConsecutiveFailures", maxFailures)
                .withDetail("gapAlertThresholdSeconds", threshold.getSeconds())
                .build();
    }
}
