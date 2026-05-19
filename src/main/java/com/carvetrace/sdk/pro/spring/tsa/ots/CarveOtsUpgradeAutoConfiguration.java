/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa.ots;

import com.carvetrace.verify.tsa.OpenTimestampsClient;
import com.carvetrace.verify.tsa.ots.DefaultOtsService;
import com.carvetrace.verify.tsa.ots.OtsService;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * Auto-configures the v0.3 OpenTimestamps Bitcoin-anchor scheduler when
 * {@code carvetrace.ots.upgrade.enabled=true}. Private {@link ScheduledExecutorService}, started
 * in {@code afterPropertiesSet}, shutdown in {@code destroy}, no {@code @EnableScheduling}
 * required.
 *
 * <p>ANCHOR_SIMPLIFICATION (v0.3 follow-up) — the scheduler is now the SOLE periodic anchoring
 * mechanism. Each tick does two things :
 *
 * <ol>
 *   <li><b>Initial anchor</b> — if a {@code @Qualifier("carveTraceChainHeadSupplier")
 *       Supplier&lt;byte[]&gt;} bean is wired AND the store overrides
 *       {@link OtsUpgradeStore#persistFreshAnchor(byte[], byte[], String)}, submit the current
 *       chain head to the configured OTS calendars and persist the resulting partial proof.
 *       Idempotent : skips when the current head equals the head anchored on the previous tick.
 *   <li><b>Upgrade loop</b> — iterate every {@link OtsUpgradeStore#pending()} anchor and call
 *       {@link OtsService#upgrade(byte[], byte[])} to fetch the Bitcoin block confirmation as
 *       soon as one becomes available (typically 1–6 hours after initial submission).
 * </ol>
 *
 * <p>If no store is wired the scheduler logs a one-time startup notice and otherwise no-ops, so
 * the autoconfig stays harmless to deployments that prefer the manual {@code carvetrace tsa
 * upgrade-ots} CLI path.
 */
@AutoConfiguration
@EnableConfigurationProperties(CarveOtsUpgradeProperties.class)
@ConditionalOnProperty(
        prefix = "carvetrace.ots.upgrade",
        name = "enabled",
        havingValue = "true")
public class CarveOtsUpgradeAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OtsService carveTraceOtsService() {
        return new DefaultOtsService();
    }

    @Bean
    @ConditionalOnMissingBean
    public OpenTimestampsClient carveTraceOpenTimestampsClient(CarveOtsUpgradeProperties props) {
        OpenTimestampsClient.Builder b =
                OpenTimestampsClient.builder().timeout(Duration.ofSeconds(15));
        if (props.calendars() == null || props.calendars().isEmpty()) {
            b.addDefaultCalendars();
        } else {
            for (String url : props.calendars()) {
                if (url != null && !url.isBlank()) b.addCalendar(url.trim());
            }
        }
        return b.build();
    }

    @Bean
    public OtsUpgradeScheduler carveTraceOtsUpgradeScheduler(
            CarveOtsUpgradeProperties props,
            OtsService service,
            OpenTimestampsClient otsClient,
            ObjectProvider<OtsUpgradeStore> store,
            @Qualifier("carveTraceChainHeadSupplier") @Lazy
                    ObjectProvider<Supplier<byte[]>> headSupplier,
            @Qualifier("carveTraceChainSeqSupplier") @Lazy
                    ObjectProvider<Supplier<Long>> chainSeqSupplier) {
        return new OtsUpgradeScheduler(
                props,
                service,
                otsClient,
                store.getIfAvailable(() -> OtsUpgradeStore.NO_OP),
                headSupplier.getIfAvailable(),
                chainSeqSupplier.getIfAvailable());
    }

    /**
     * Periodic anchor + upgrade loop. Initial-anchor path is gated on the chain-head supplier
     * being wired AND the store implementing {@code persistFreshAnchor} (i.e. not the NO_OP
     * sentinel). Upgrade path runs unconditionally so existing pending anchors continue to be
     * processed even when the operator has not wired a head supplier.
     */
    public static class OtsUpgradeScheduler implements InitializingBean, DisposableBean {

        private static final Logger LOG = Logger.getLogger(OtsUpgradeScheduler.class.getName());

        private final CarveOtsUpgradeProperties props;
        private final OtsService service;
        private final OpenTimestampsClient otsClient;
        private final OtsUpgradeStore store;
        private final Supplier<byte[]> headSupplier;
        // CARVETRACE.V04.TSA_CADENCE_REFACTOR Phase 7 — optional chain-seq supplier so the OTS
        // scheduler can populate covers_chain_seq_from/to on the persisted anchor (Q5 : unify
        // the proto shape between OTS and RFC 3161 schedulers).
        private final Supplier<Long> chainSeqSupplier;
        private final AtomicInteger upgradedThisLifecycle = new AtomicInteger(0);
        private final AtomicInteger pendingObservedLastRun = new AtomicInteger(0);
        private final AtomicInteger freshAnchorsThisLifecycle = new AtomicInteger(0);
        // Pre-commit audit P4.a / P4.b — track persist failures and uncaught Throwables
        // separately so the OTS scheduler surfaces the same shape as the TSA scheduler.
        // For OTS specifically, persist failures are LESS critical than for TSA — the OTS
        // proof can be re-fetched from a public Bitcoin calendar at the next tick because
        // calendars are free and idempotent (no paid asset lost). The scheduler-death issue
        // (uncaught throwable suppressing scheduleAtFixedRate) is the same, however, and
        // must be defended against.
        private final AtomicInteger persistFailures = new AtomicInteger(0);
        private final AtomicInteger schedulerTickUncaught = new AtomicInteger(0);
        private final AtomicReference<byte[]> lastAnchoredHead = new AtomicReference<>();
        private final AtomicReference<Long> lastAnchoredSeq = new AtomicReference<>(-1L);
        private ScheduledExecutorService exec;

        public OtsUpgradeScheduler(
                CarveOtsUpgradeProperties props, OtsService service, OtsUpgradeStore store) {
            // Test-friendly overload — wires a default OTS client.
            this(
                    props,
                    service,
                    OpenTimestampsClient.builder()
                            .timeout(Duration.ofSeconds(15))
                            .addDefaultCalendars()
                            .build(),
                    store,
                    null,
                    null);
        }

        public OtsUpgradeScheduler(
                CarveOtsUpgradeProperties props,
                OtsService service,
                OpenTimestampsClient otsClient,
                OtsUpgradeStore store,
                Supplier<byte[]> headSupplier) {
            // Backwards-compat overload — pre-Phase-7 callers don't have a chain-seq supplier.
            this(props, service, otsClient, store, headSupplier, null);
        }

        public OtsUpgradeScheduler(
                CarveOtsUpgradeProperties props,
                OtsService service,
                OpenTimestampsClient otsClient,
                OtsUpgradeStore store,
                Supplier<byte[]> headSupplier,
                Supplier<Long> chainSeqSupplier) {
            this.props = props;
            this.service = service;
            this.otsClient = otsClient;
            this.store = store;
            this.headSupplier = headSupplier;
            this.chainSeqSupplier = chainSeqSupplier;
        }

        public int upgradedThisLifecycle() {
            return upgradedThisLifecycle.get();
        }

        public int pendingObservedLastRun() {
            return pendingObservedLastRun.get();
        }

        public int freshAnchorsThisLifecycle() {
            return freshAnchorsThisLifecycle.get();
        }

        /** Pre-commit audit P4.b — read-side accessor for the persist-failure counter. */
        public int persistFailureCount() {
            return persistFailures.get();
        }

        /**
         * Pre-commit audit P4.c — read-side accessor for the Layer-2 uncaught counter. Tests
         * use this to assert that the top-level Throwable wrap fired and the scheduler thread
         * survived.
         */
        public int schedulerTickUncaughtCount() {
            return schedulerTickUncaught.get();
        }

        @Override
        public void afterPropertiesSet() {
            if (store == OtsUpgradeStore.NO_OP) {
                LOG.info(
                        "OTS scheduler enabled but no OtsUpgradeStore bean is wired ; scheduler"
                                + " will be a no-op until one is provided.");
            }
            if (headSupplier == null) {
                LOG.info(
                        "OTS scheduler : no carveTraceChainHeadSupplier wired ; initial-anchor"
                                + " path disabled (upgrade loop still runs for existing"
                                + " pending anchors).");
            }
            exec =
                    Executors.newSingleThreadScheduledExecutor(
                            r -> {
                                Thread t = new Thread(r, "carvetrace-ots-upgrade");
                                t.setDaemon(true);
                                return t;
                            });
            long ms = Math.max(1L, props.interval().toMillis());
            exec.scheduleAtFixedRate(this::runOnce, ms, ms, TimeUnit.MILLISECONDS);
        }

        @Override
        public void destroy() {
            if (exec != null) exec.shutdownNow();
        }

        /**
         * Visible for testing — the body of one anchor + upgrade cycle.
         *
         * <p>Pre-commit audit P4.a — wraps the inner body in {@code try/catch (Throwable)}.
         * Mirrors the {@code TsaScheduler.runOnce} Layer-2 defence : if any Throwable escapes
         * the inner body, {@link java.util.concurrent.ScheduledExecutorService#scheduleAtFixedRate}
         * would suppress subsequent executions and silently kill the scheduler thread.
         */
        public void runOnce() {
            try {
                runOnceInner();
            } catch (Throwable t) {
                schedulerTickUncaught.incrementAndGet();
                LOG.log(
                        Level.SEVERE,
                        "ots.scheduler_tick_uncaught — scheduler kept alive ; investigate",
                        t);
            }
        }

        private void runOnceInner() {
            // PHASE 1 — initial anchor over the current chain head, if wiring permits.
            if (headSupplier != null && store != OtsUpgradeStore.NO_OP) {
                try {
                    byte[] head = headSupplier.get();
                    if (head != null && head.length == 32 && !sameAsLast(head)) {
                        OpenTimestampsClient.OtsResult res = otsClient.requestProof(head);
                        // Phase 7 : populate covers_chain_seq_from/to when a seq supplier is
                        // wired. from = previous anchor's seq + 1 (continuity convention) ;
                        // to = current chain head's seq. Both default to -1L if the supplier
                        // is missing, signalling "legacy semantics" to downstream readers.
                        long currentSeq =
                                chainSeqSupplier == null ? -1L : safeSeq(chainSeqSupplier);
                        long fromSeq;
                        if (currentSeq < 0L) {
                            fromSeq = -1L;
                        } else {
                            long lastSeq = lastAnchoredSeq.get();
                            fromSeq = lastSeq < 0L ? 0L : lastSeq + 1L;
                        }
                        try {
                            store.persistFreshAnchor(
                                    head, res.proof(), res.calendar(), fromSeq, currentSeq);
                        } catch (RuntimeException persistFailure) {
                            // Pre-commit audit P4.a — separate persist branch. Unlike TSA,
                            // OTS proofs are free + idempotent : a missed persist will be
                            // re-attempted on the next tick when the chain head moves. So
                            // we don't need to log the proof bytes for manual recovery ;
                            // we just count + log so the failure isn't silent.
                            persistFailures.incrementAndGet();
                            LOG.log(
                                    Level.SEVERE,
                                    "ots.initial_anchor_persist_failed"
                                            + " calendar=" + res.calendar()
                                            + " covers=" + fromSeq + ".." + currentSeq
                                            + " err=" + persistFailure.getMessage(),
                                    persistFailure);
                            // Skip the lastAnchored* updates so the next tick re-attempts
                            // with the same head.
                            return;
                        }
                        lastAnchoredHead.set(head.clone());
                        if (currentSeq >= 0L) lastAnchoredSeq.set(currentSeq);
                        freshAnchorsThisLifecycle.incrementAndGet();
                    }
                } catch (Exception e) {
                    LOG.log(
                            Level.WARNING,
                            "OTS initial-anchor failed (will retry next tick) : "
                                    + e.getMessage());
                }
            }
            // PHASE 2 — existing pending-upgrade loop.
            try {
                List<OtsUpgradeStore.PendingAnchor> pending = store.pending();
                pendingObservedLastRun.set(pending.size());
                for (OtsUpgradeStore.PendingAnchor a : pending) {
                    OtsService.UpgradeOutcome outcome =
                            service.upgrade(a.proofBytes(), a.originalDigest());
                    store.record(a, outcome);
                    if (outcome.upgraded() && outcome.btcBlockHeight() > 0) {
                        upgradedThisLifecycle.incrementAndGet();
                    }
                }
            } catch (Exception e) {
                LOG.log(Level.WARNING, "OTS upgrade cycle threw", e);
            }
        }

        private boolean sameAsLast(byte[] head) {
            byte[] prev = lastAnchoredHead.get();
            return prev != null && Arrays.equals(prev, head);
        }

        /** Defensive : return -1L on any exception from the operator-supplied seq supplier. */
        private static long safeSeq(Supplier<Long> sup) {
            try {
                Long v = sup.get();
                return v == null ? -1L : v;
            } catch (Exception e) {
                return -1L;
            }
        }
    }
}
