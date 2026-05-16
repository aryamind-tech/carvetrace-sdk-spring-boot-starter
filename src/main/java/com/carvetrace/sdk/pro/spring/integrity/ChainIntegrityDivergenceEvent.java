/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import org.springframework.context.ApplicationEvent;

/**
 * Spring application event published by {@link ChainIntegrityChecker} when a chain self-verification
 * fails. Applications hook this to drive their own alerting, circuit-breakers, or shutdown logic.
 *
 * <p>The event carries the full {@link IntegrityCheckResult} so listeners can inspect the offending
 * sequence index, the human-readable reason, and the duration of the failed check.
 */
public final class ChainIntegrityDivergenceEvent extends ApplicationEvent {

    private final IntegrityCheckResult result;

    public ChainIntegrityDivergenceEvent(Object source, IntegrityCheckResult result) {
        super(source);
        this.result = result;
    }

    public IntegrityCheckResult result() {
        return result;
    }
}
