/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.time.Duration;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * v0.2.11 — operator-facing REST endpoint reporting TSA scheduler health. Mirrors the v0.2.4
 * chain-integrity and v0.2.10 anchor-publisher-status surfaces ; wired conditionally on
 * Spring MVC.
 *
 * <p>{@code GET /api/v1/tsa/status} returns the consecutive-failure count, the last successful
 * anchor wall-clock, and the configured escalation thresholds. Operators read this for
 * automated dashboards ; the existing {@code /actuator/health/tsa} indicator (v0.2.9) is the
 * Spring Boot Actuator-native surface for the same data.
 */
@RestController
@RequestMapping("/api/v1/tsa")
public class TsaSchedulerStatusController {

    private final CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler;

    public TsaSchedulerStatusController(CarveTsaAutoConfiguration.TsaAnchorScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @GetMapping("/status")
    public TsaSchedulerStatusDto status() {
        Instant last = scheduler.lastSuccessfulAnchorAt();
        long gapSeconds =
                last == null
                        ? -1L
                        : Math.max(0L, Duration.between(last, Instant.now()).getSeconds());
        CarveTsaProperties.FailurePolicy policy = scheduler.failurePolicy();
        return new TsaSchedulerStatusDto(
                scheduler.consecutiveFailures(),
                last,
                gapSeconds,
                policy.maxConsecutiveFailures(),
                policy.gapAlertThreshold().getSeconds(),
                policy.onEscalation().name());
    }

    public record TsaSchedulerStatusDto(
            int consecutiveFailures,
            Instant lastSuccessfulAnchorAt,
            long gapSeconds,
            int maxConsecutiveFailures,
            long gapAlertThresholdSeconds,
            String onEscalation) {}
}
