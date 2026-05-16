/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the v0.1.1 TSA anchor scheduler. Bound from {@code application.yml}
 * under prefix {@code carvetrace.tsa} :
 *
 * <pre>{@code
 * carvetrace:
 *   tsa:
 *     enabled: true
 *     anchor-interval: PT1H
 *     anchors-dir: /var/lib/carvetrace/tsa-anchors
 *     providers:
 *       - name: DigiCert
 *         url: http://timestamp.digicert.com
 *       - name: Sectigo
 *         url: http://timestamp.sectigo.com
 * }</pre>
 *
 * <p>Defaults : disabled (the operator MUST opt in by setting at least one provider URL),
 * 1-hour anchor interval, anchors stored in {@code <java.io.tmpdir>/carvetrace-tsa-anchors}.
 */
@ConfigurationProperties(prefix = "carvetrace.tsa")
public record CarveTsaProperties(
        boolean enabled,
        Duration anchorInterval,
        Path anchorsDir,
        List<ProviderProperties> providers) {

    public CarveTsaProperties {
        if (anchorInterval == null) anchorInterval = Duration.ofHours(1);
        if (providers == null) providers = List.of();
    }

    public record ProviderProperties(String name, String url) {}
}
