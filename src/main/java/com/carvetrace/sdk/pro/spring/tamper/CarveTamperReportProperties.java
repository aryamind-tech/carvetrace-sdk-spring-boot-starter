/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tamper;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * USER.REPORT.UPGRADE.V2 D2 — Spring properties for the auto-emitting TamperReport bean.
 *
 * <pre>{@code
 * carvetrace:
 *   integrity:
 *     tamper-reports:
 *       enabled: true
 *       dir: /var/lib/carvetrace/tamper-reports
 *       signing-key-path: /etc/carvetrace/keys/producer.pem
 *       producer-id: acme-payments
 *       producer-display-name: "Acme Payments"
 *       producer-shard-id: 0
 *       carve-data-source: postgres-prod
 * }</pre>
 *
 * <p>The bean only activates when {@code enabled=true} AND {@code signingKeyPath} is set. Without
 * the signing key, the bean logs an INFO line at startup and registers nothing — the same
 * graceful pattern as the TSA scheduler.
 */
@ConfigurationProperties(prefix = "carvetrace.integrity.tamper-reports")
public record CarveTamperReportProperties(
        boolean enabled,
        String dir,
        String signingKeyPath,
        String producerId,
        String producerDisplayName,
        int producerShardId,
        String carveDataSource) {

    public CarveTamperReportProperties {
        if (dir == null) dir = System.getProperty("java.io.tmpdir") + "/carvetrace-tamper-reports";
        if (producerId == null) producerId = "default";
        if (producerDisplayName == null) producerDisplayName = "";
        if (carveDataSource == null) carveDataSource = "";
    }

    public static CarveTamperReportProperties defaults() {
        return new CarveTamperReportProperties(false, null, null, "default", "", 0, "");
    }
}
