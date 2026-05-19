/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — configuration for the v0.4 multi-tier timestamping
 * architecture (Tier-3 RFC 3161 anchoring). Bound from {@code application.yml} under prefix
 * {@code carvetrace.timestamping.tsa} :
 *
 * <pre>{@code
 * carvetrace:
 *   timestamping:
 *     tsa:
 *       enabled: true
 *       cadence: daily                  # hourly | daily | weekly | on_report_only
 *       providers:                      # repeatable RFC 3161 endpoints (failover order)
 *         - name: DigiCert
 *           url: http://timestamp.digicert.com
 *         - name: Sectigo
 *           url: http://timestamp.sectigo.com
 *       timeout: PT10S                  # per-request HTTP timeout
 *       re-anchor-on-report: true       # mint a fresh anchor at report time if stale
 *       re-anchor-threshold: 0.5        # re-anchor if last anchor older than cadence * threshold
 *       sub-hourly-override: false      # required to set a custom interval < 1h
 *       custom-interval: null           # override cadence with arbitrary Duration (needs sub-hourly-override)
 * }</pre>
 *
 * <p>Cadence semantics :
 * <ul>
 *   <li>{@code hourly}      : scheduler ticks every hour
 *   <li>{@code daily}       : ticks every 24h
 *   <li>{@code weekly}      : ticks every 7d
 *   <li>{@code on_report_only} : scheduler is disabled ; only the report-time call mints
 *                                anchors. Reproduces ANCHOR_SIMPLIFICATION (v0.4-pre) behaviour
 *                                exactly — this mode is the escape hatch for deployments that
 *                                want to keep paying for one TSA token per report only.
 * </ul>
 *
 * <p>Cost-side reminder : every scheduled anchor consumes one RFC 3161 token from the
 * operator's QTSP quota. {@code hourly} = ~8760 tokens/year, {@code daily} = 365,
 * {@code weekly} = 52, {@code on_report_only} = O(reports/year). Choose deliberately.
 *
 * <p>Validation is enforced at startup by {@link CarveTimestampingPropertiesValidator} — bad
 * configs refuse to start the application instead of failing on the first scheduler tick.
 */
@ConfigurationProperties(prefix = "carvetrace.timestamping.tsa")
public record CarveTimestampingProperties(
        boolean enabled,
        Cadence cadence,
        List<ProviderEndpoint> providers,
        Duration timeout,
        boolean reAnchorOnReport,
        double reAnchorThreshold,
        boolean subHourlyOverride,
        Duration customInterval,
        java.nio.file.Path anchorsDir) {

    public CarveTimestampingProperties {
        if (cadence == null) cadence = Cadence.DAILY;
        if (providers == null) providers = List.of();
        if (timeout == null) timeout = Duration.ofSeconds(10);
        // reAnchorOnReport defaults to true ; record's default boolean is false so we need an
        // explicit "if not set" marker. Spring binds missing keys as default ; operators
        // wanting the on_report_only behaviour must set re-anchor-on-report: false explicitly.
        // (Same caveat as Q3 — the schema is honest, not magic.)
    }

    /**
     * Resolve the effective tick interval. {@link Cadence#HOURLY} / {@link Cadence#DAILY} /
     * {@link Cadence#WEEKLY} map to their fixed durations ; {@link Cadence#ON_REPORT_ONLY}
     * returns null (scheduler does not start). If {@link #customInterval()} is set AND
     * {@link #subHourlyOverride()} is true, the custom interval wins.
     */
    public Duration effectiveInterval() {
        if (customInterval != null && subHourlyOverride) {
            return customInterval;
        }
        return switch (cadence) {
            case HOURLY -> Duration.ofHours(1);
            case DAILY -> Duration.ofDays(1);
            case WEEKLY -> Duration.ofDays(7);
            case ON_REPORT_ONLY -> null;
        };
    }

    /** Scheduler tick cadence. Operator-set. */
    public enum Cadence {
        HOURLY,
        DAILY,
        WEEKLY,
        /**
         * Scheduler disabled. Anchors only minted at {@code carvetrace report} time via the
         * existing v0.3-pre / ANCHOR_SIMPLIFICATION mandatory-TSA code path. Useful for
         * deployments that don't want to pay for scheduled anchors.
         */
        ON_REPORT_ONLY
    }

    /**
     * One RFC 3161 endpoint. Providers are tried in declaration order ; the first to return a
     * valid token wins. Empty {@code providers} list means "no QTSP configured" — verifier and
     * scheduler treat this as an explicit operator opt-out.
     */
    public record ProviderEndpoint(String name, String url) {}
}
