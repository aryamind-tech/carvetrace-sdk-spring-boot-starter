/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the v0.2.4 chain self-verification scheduler. Bound from
 * {@code application.yml} under prefix {@code carvetrace.integrity} :
 *
 * <pre>{@code
 * carvetrace:
 *   integrity:
 *     enabled: true
 *     check-interval-ms: 600000        # 10 minutes
 *     full-check-on-startup: true
 *     fail-fast-on-divergence: false   # close the ApplicationContext on FAIL
 * }</pre>
 *
 * <p>Defaults : enabled, 10-minute interval, full check on startup, fail-fast OFF (operator opts
 * in for "halt the producer if the chain is corrupt" semantics).
 */
@ConfigurationProperties(prefix = "carvetrace.integrity")
public record CarveIntegrityProperties(
        boolean enabled,
        long checkIntervalMs,
        boolean fullCheckOnStartup,
        boolean failFastOnDivergence) {

    public CarveIntegrityProperties {
        if (checkIntervalMs <= 0L) checkIntervalMs = 600_000L;
    }

    public static CarveIntegrityProperties defaults() {
        return new CarveIntegrityProperties(true, 600_000L, true, false);
    }
}
