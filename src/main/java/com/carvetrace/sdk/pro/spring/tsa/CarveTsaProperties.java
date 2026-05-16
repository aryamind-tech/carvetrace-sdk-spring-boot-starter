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
 * Configuration properties for the v0.1.1 TSA anchor scheduler + v0.2.9 hardening. Bound from
 * {@code application.yml} under prefix {@code carvetrace.tsa} :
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
 *     failure-policy:
 *       max-consecutive-failures: 5      # v0.2.9 — escalate after this many
 *       gap-alert-threshold: PT1H        # v0.2.9 — alert if no anchor in this window
 *       on-escalation: WARN              # v0.2.9 — WARN | HALT | PUBLISH
 * }</pre>
 */
@ConfigurationProperties(prefix = "carvetrace.tsa")
public record CarveTsaProperties(
        boolean enabled,
        Duration anchorInterval,
        Path anchorsDir,
        List<ProviderProperties> providers,
        FailurePolicy failurePolicy,
        Mode mode) {

    public CarveTsaProperties {
        if (anchorInterval == null) anchorInterval = Duration.ofHours(1);
        if (providers == null) providers = List.of();
        if (failurePolicy == null) failurePolicy = FailurePolicy.defaults();
        if (mode == null) mode = Mode.FILE;
    }

    /**
     * v0.2.5 — anchor storage mode.
     *
     * <ul>
     *   <li>{@code FILE} (default, backward-compat) : scheduler writes
     *       {@code anchor-&lt;hlc&gt;.tsaa} files into {@code anchorsDir} ; v0.2.3 behaviour.
     *   <li>{@code CHAIN} : scheduler writes an {@code ExternalTimeAnchor}-payload chain event
     *       via {@link com.carvetrace.sdk.pro.anchor.TsaAnchorChainEmitter} so the anchor
     *       cryptographically fixes every earlier event. Operators set {@code mode=CHAIN}
     *       once their producer wiring supplies a {@code ProducerContext} bean.
     * </ul>
     */
    public enum Mode {
        FILE,
        CHAIN
    }

    public record ProviderProperties(String name, String url) {}

    /**
     * v0.2.9 — escalation policy for repeated TSA anchor failures. See
     * RECON_TAMPER_PROTECTIONS §5 finding 4.
     */
    public record FailurePolicy(
            int maxConsecutiveFailures,
            Duration gapAlertThreshold,
            OnEscalation onEscalation) {

        public FailurePolicy {
            if (maxConsecutiveFailures <= 0) maxConsecutiveFailures = 5;
            if (gapAlertThreshold == null) gapAlertThreshold = Duration.ofHours(1);
            if (onEscalation == null) onEscalation = OnEscalation.WARN;
        }

        public static FailurePolicy defaults() {
            return new FailurePolicy(5, Duration.ofHours(1), OnEscalation.WARN);
        }
    }

    public enum OnEscalation {
        /** Log ERROR + publish {@code TsaAnchorEscalationEvent}. Default. */
        WARN,
        /** Log ERROR + publish the event + close the {@code ApplicationContext}. */
        HALT,
        /** Log INFO + publish the event ; do not surface as failure. */
        PUBLISH
    }
}
