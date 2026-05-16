/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.time.Duration;
import java.time.Instant;
import org.springframework.context.ApplicationEvent;

/**
 * v0.2.9 — published when the TSA anchor scheduler crosses a failure threshold
 * ({@code max-consecutive-failures}) or a freshness threshold ({@code gap-alert-threshold}).
 * Applications hook this for paging, circuit-breaking, or out-of-band escalation.
 */
public final class TsaAnchorEscalationEvent extends ApplicationEvent {

    public enum Reason {
        /** {@code consecutiveFailures} crossed the configured threshold. */
        CONSECUTIVE_FAILURES,
        /** {@code now - lastSuccessfulAnchorAt} crossed the gap threshold. */
        STALENESS
    }

    private final Reason reason;
    private final int consecutiveFailures;
    private final Instant lastSuccessfulAnchorAt;
    private final Duration gap;

    public TsaAnchorEscalationEvent(
            Object source,
            Reason reason,
            int consecutiveFailures,
            Instant lastSuccessfulAnchorAt,
            Duration gap) {
        super(source);
        this.reason = reason;
        this.consecutiveFailures = consecutiveFailures;
        this.lastSuccessfulAnchorAt = lastSuccessfulAnchorAt;
        this.gap = gap;
    }

    public Reason reason() {
        return reason;
    }

    public int consecutiveFailures() {
        return consecutiveFailures;
    }

    public Instant lastSuccessfulAnchorAt() {
        return lastSuccessfulAnchorAt;
    }

    public Duration gap() {
        return gap;
    }
}
