/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.anchor;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * v0.2.7 (CARVETRACE.ANCHOR.PUBLISHER) — configuration for external anchor publishing. Bound
 * under prefix {@code carvetrace.anchor.publisher} :
 *
 * <pre>{@code
 * carvetrace:
 *   anchor:
 *     publisher:
 *       enabled: true
 *       timeout-ms: 5000
 *       targets:
 *         - type: file
 *           id: local-evidence
 *           directory: /var/lib/carvetrace/anchors
 *         - type: webhook
 *           id: splunk-hec
 *           url: https://splunk.corp.acme.com:8088/services/collector
 *           hmac-secret-env: SPLUNK_HMAC_SECRET
 * }</pre>
 *
 * <p>Default : disabled. The producer's chain remains authoritative ; publication is the
 * "two-out-of-two compromise needed" defense layer.
 */
@ConfigurationProperties(prefix = "carvetrace.anchor.publisher")
public record CarveAnchorPublisherProperties(
        boolean enabled, Duration timeout, List<TargetProperties> targets) {

    public CarveAnchorPublisherProperties {
        if (timeout == null) timeout = Duration.ofSeconds(5);
        if (targets == null) targets = List.of();
    }

    public enum Type {
        FILE,
        WEBHOOK,
        SYSLOG
    }

    /** v0.2.10 — syslog transport. */
    public enum SyslogProtocol {
        UDP,
        TCP
    }

    public record TargetProperties(
            Type type,
            String id,
            Path directory,
            String url,
            String hmacSecretEnv,
            String producerIdHeader,
            // v0.2.10 — SYSLOG fields. Null for non-SYSLOG types.
            String host,
            Integer port,
            SyslogProtocol protocol,
            String hostnameField,
            String procId) {}
}
