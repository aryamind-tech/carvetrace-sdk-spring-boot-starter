/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the v0.1.1 outbox under prefix {@code carvetrace.outbox} :
 *
 * <pre>{@code
 * carvetrace:
 *   outbox:
 *     enabled: true
 *     poll-interval-ms: 100
 *     batch-size: 100
 *     max-retries: 5
 *     retry-backoff-ms: 1000
 * }</pre>
 *
 * <p>Defaults : disabled. Operators MUST set {@code enabled: true} (and have JPA on the
 * classpath) for the outbox autoconfig to register beans.
 */
@ConfigurationProperties(prefix = "carvetrace.outbox")
public record CarveOutboxProperties(
        boolean enabled,
        long pollIntervalMs,
        int batchSize,
        int maxRetries,
        long retryBackoffMs) {

    public CarveOutboxProperties {
        if (pollIntervalMs <= 0) pollIntervalMs = 100L;
        if (batchSize <= 0) batchSize = 100;
        if (maxRetries <= 0) maxRetries = 5;
        if (retryBackoffMs <= 0) retryBackoffMs = 1000L;
    }
}
