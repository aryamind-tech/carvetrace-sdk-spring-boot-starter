/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.outbox.integrity;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for v0.2.8 outbox row-integrity. Bound under
 * {@code carvetrace.outbox.integrity} :
 *
 * <pre>{@code
 * carvetrace:
 *   outbox:
 *     integrity:
 *       enabled: true                                    # default
 *       hmac-secret-env: CARVETRACE_OUTBOX_HMAC          # name of env var holding the secret
 * }</pre>
 *
 * <p>The env-var indirection keeps the secret out of {@code application.yml} and out of process
 * dumps the operator might inadvertently share.
 */
@ConfigurationProperties(prefix = "carvetrace.outbox.integrity")
public record CarveOutboxIntegrityProperties(boolean enabled, String hmacSecretEnv) {

    public CarveOutboxIntegrityProperties {
        if (hmacSecretEnv == null || hmacSecretEnv.isBlank()) {
            hmacSecretEnv = "CARVETRACE_OUTBOX_HMAC";
        }
    }

    public static CarveOutboxIntegrityProperties defaults() {
        return new CarveOutboxIntegrityProperties(true, "CARVETRACE_OUTBOX_HMAC");
    }
}
