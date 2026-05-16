/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the v0.2.x boot-time outbox schema precondition. Bound under
 * {@code carvetrace.outbox.schema-precondition} :
 *
 * <pre>{@code
 * carvetrace:
 *   outbox:
 *     schema-precondition:
 *       enabled: true                      # default — opt out with `false`
 * }</pre>
 *
 * <p>When enabled (default), the starter probes the {@code carvetrace_outbox} table at boot to
 * confirm that the v0.2.8 {@code integrity_mac} column has been provisioned. Operators who manage
 * the schema entirely out-of-band (e.g. via a separate migration runner that the application
 * doesn't see) can disable the check.
 */
@ConfigurationProperties(prefix = "carvetrace.outbox.schema-precondition")
public record CarveOutboxSchemaPreconditionProperties(boolean enabled) {

    public static CarveOutboxSchemaPreconditionProperties defaults() {
        return new CarveOutboxSchemaPreconditionProperties(true);
    }
}
