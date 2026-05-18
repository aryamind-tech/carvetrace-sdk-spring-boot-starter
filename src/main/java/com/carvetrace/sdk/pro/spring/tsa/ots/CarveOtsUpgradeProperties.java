/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa.ots;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the v0.3 OpenTimestamps Bitcoin-anchor scheduler. Bound from
 * {@code application.yml} under prefix {@code carvetrace.ots.upgrade} :
 *
 * <pre>{@code
 * carvetrace:
 *   ots:
 *     upgrade:
 *       enabled: true
 *       interval: PT1H
 *       max-attempts-per-anchor: 10
 *       calendars:                       # optional — defaults to public calendars
 *         - https://alice.btc.calendar.opentimestamps.org/digest
 *         - https://bob.btc.calendar.opentimestamps.org/digest
 * }</pre>
 *
 * <p>The scheduler does two things per tick :
 *
 * <ol>
 *   <li>If a {@code carveTraceChainHeadSupplier} bean is wired and the store overrides
 *       {@link OtsUpgradeStore#persistFreshAnchor(byte[], byte[], String)}, submit a fresh
 *       OTS anchor over the current chain head to the configured calendars.
 *   <li>Iterate every pending anchor returned by {@link OtsUpgradeStore#pending()} and call
 *       {@link com.carvetrace.verify.tsa.ots.OtsService#upgrade(byte[], byte[])} to fetch the
 *       Bitcoin block confirmation when one is available.
 * </ol>
 *
 * <p>Without a store, no anchors are reachable and the scheduler logs a single startup notice
 * and otherwise no-ops.
 */
@ConfigurationProperties(prefix = "carvetrace.ots.upgrade")
public record CarveOtsUpgradeProperties(
        boolean enabled, Duration interval, int maxAttemptsPerAnchor, List<String> calendars) {

    public CarveOtsUpgradeProperties {
        if (interval == null) interval = Duration.ofHours(1);
        if (maxAttemptsPerAnchor <= 0) maxAttemptsPerAnchor = 10;
        if (calendars == null) calendars = List.of();
    }
}
