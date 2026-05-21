/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.protocol.report.proto.TsaAnchor;
import com.carvetrace.sdk.pro.spring.tsa.CarveTimestampingProperties.Cadence;
import com.carvetrace.sdk.pro.spring.tsa.CarveTimestampingProperties.ProviderEndpoint;
import com.carvetrace.verify.tsa.TsaClient;
import com.carvetrace.verify.tsa.TsaClient.TsaResult;
import com.carvetrace.verify.tsa.TsaException;
import com.google.protobuf.ByteString;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LongSummaryStatistics;
import java.util.Objects;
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

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — cadence-configurable RFC 3161 TSA scheduler.
 *
 * <p>Lifecycle mirrors {@link com.carvetrace.sdk.pro.spring.tsa.ots.CarveOtsUpgradeAutoConfiguration.OtsUpgradeScheduler} :
 * private {@link ScheduledExecutorService}, started in {@link #afterPropertiesSet()}, shut down
 * in {@link #destroy()}, no {@code @EnableScheduling} required.
 *
 * <p>Behaviour per cadence (controlled by {@link CarveTimestampingProperties#cadence()}) :
 *
 * <ul>
 *   <li>{@code HOURLY} / {@code DAILY} / {@code WEEKLY} : scheduler ticks at the configured
 *       interval. Each tick fetches the current chain head + seq, requests an RFC 3161 token
 *       from the first reachable provider in {@link CarveTimestampingProperties#providers()},
 *       wraps the token in a {@link TsaAnchor} with explicit {@code covers_chain_seq_from/to},
 *       persists via {@link TsaAnchorStore#persistFreshAnchor(TsaAnchor)}.
 *   <li>{@code ON_REPORT_ONLY} : scheduler is disabled. Only the
 *       {@link #ensureFreshAnchorForReport(long, long)} call from {@code ReportCommand} mints
 *       anchors. Reproduces ANCHOR_SIMPLIFICATION behaviour exactly — the v0.4-pre escape
 *       hatch.
 * </ul>
 *
 * <p>Failure handling (operator decision Q2) : <b>fail-silent but observable</b>. A failed
 * tick :
 *
 * <ol>
 *   <li>logs structured WARN with QTSP names + {@code consecutive_failures} count
 *   <li>enqueues the chain head into a bounded retry queue (capacity 100, oldest evicted when
 *       full ; eviction logged WARN)
 *   <li>increments Micrometer counters
 *       {@code carvetrace_tsa_anchor_attempts_total{qtsp,outcome}}
 *   <li>when {@code consecutive_failures >= 3} : the next failure log becomes ERROR (degraded
 *       status), surfaced for the Phase 03 dashboard widget
 * </ol>
 *
 * <p>The chain write path is unaffected by TSA failures — events keep being signed + chained ;
 * OTS Bitcoin remains the long-horizon fallback.
 *
 * <p><b>Testability</b> : a {@link Clock} is injected so unit tests can advance time with
 * {@code Clock.fixed(...)} instead of waiting on wall-clock.
 */
public class TsaScheduler implements InitializingBean, DisposableBean {

    private static final Logger LOG = Logger.getLogger(TsaScheduler.class.getName());

    /** Per operator decision Q2 : retry queue capacity ; oldest evicted when full. */
    static final int RETRY_QUEUE_CAPACITY = 100;

    /** Per operator decision Q2 : consecutive-failures threshold above which logs become ERROR. */
    static final int DEGRADED_THRESHOLD = 3;

    private final CarveTimestampingProperties props;
    private final TsaAnchorStore store;
    private final Supplier<byte[]> chainHeadSupplier;
    private final Supplier<Long> chainSeqSupplier;
    private final Clock clock;
    private final TsaTokenSource tokenSource;

    private final Counter attemptsSuccess;
    private final Counter attemptsFailedPrimary;
    private final Counter attemptsFailedFallback;
    private final Counter retryEvictions;
    // Pre-commit audit P4.b — dedicated counter for the "QTSP returned a paid token but the
    // local persistence layer (RocksDB) refused to store it" case. Distinct from
    // attemptsFailedPrimary because the failure mode is operationally different : QTSP
    // failures are retryable (next tick mints a new token) ; persistence failures mean the
    // token was PAID and is now lost unless the operator manually replays from the ERROR
    // log line.
    private final Counter persistFailures;
    // Pre-commit audit P4.c — count of tick invocations that were caught by the top-level
    // Throwable wrap in runOnce. Non-zero indicates either a bug in attemptAnchor's
    // catch handling or an upstream JDK / library throwing an unexpected exception class.
    private final Counter schedulerTickUncaught;

    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicInteger anchorsThisLifecycle = new AtomicInteger(0);
    private final AtomicReference<Instant> lastSuccessAt = new AtomicReference<>();
    private final AtomicReference<byte[]> lastAnchoredHead = new AtomicReference<>();

    /**
     * Bounded retry queue holding {@code chain head bytes} for ticks that failed against every
     * configured provider. Next tick pops the most recent retry entry and re-tries before
     * attempting a fresh anchor.
     */
    private final Deque<RetryEntry> retryQueue = new ArrayDeque<>(RETRY_QUEUE_CAPACITY);

    private ScheduledExecutorService exec;

    public TsaScheduler(
            CarveTimestampingProperties props,
            TsaAnchorStore store,
            Supplier<byte[]> chainHeadSupplier,
            Supplier<Long> chainSeqSupplier,
            Clock clock,
            TsaTokenSource tokenSource,
            MeterRegistry meterRegistry) {
        this.props = Objects.requireNonNull(props, "props");
        this.store = Objects.requireNonNull(store, "store");
        this.chainHeadSupplier = chainHeadSupplier;
        this.chainSeqSupplier = chainSeqSupplier;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.tokenSource = tokenSource;
        MeterRegistry mr = meterRegistry != null ? meterRegistry : new SimpleMeterRegistry();
        this.attemptsSuccess =
                Counter.builder("carvetrace_tsa_anchor_attempts_total")
                        .tag("qtsp", "any")
                        .tag("outcome", "success")
                        .register(mr);
        this.attemptsFailedPrimary =
                Counter.builder("carvetrace_tsa_anchor_attempts_total")
                        .tag("qtsp", "primary")
                        .tag("outcome", "failed")
                        .register(mr);
        this.attemptsFailedFallback =
                Counter.builder("carvetrace_tsa_anchor_attempts_total")
                        .tag("qtsp", "fallback")
                        .tag("outcome", "failed")
                        .register(mr);
        this.retryEvictions =
                Counter.builder("carvetrace_tsa_retry_queue_evictions_total").register(mr);
        this.persistFailures =
                Counter.builder("carvetrace_tsa_anchor_persist_failures_total").register(mr);
        this.schedulerTickUncaught =
                Counter.builder("carvetrace_tsa_scheduler_tick_uncaught_total").register(mr);
    }

    // ---- Lifecycle ----

    @Override
    public void afterPropertiesSet() {
        if (!props.enabled()) {
            LOG.info("TSA scheduler disabled (carvetrace.timestamping.tsa.enabled=false)");
            return;
        }
        Duration interval = props.effectiveInterval();
        if (interval == null) {
            LOG.info(
                    "TSA scheduler in ON_REPORT_ONLY mode — scheduled ticks disabled ; only"
                            + " carvetrace report invocations will mint TSA anchors");
            return;
        }
        if (store == TsaAnchorStore.NO_OP) {
            // Pre-commit audit P4.d (self-audit #2) : once
            // CarveTimestampingPropertiesValidator's rule (5) lands, missing rocksdbjni is
            // refused at startup, so the "missing-jar → NO_OP fallback" production path is
            // unreachable. The WARN remains because unit tests still inject NO_OP
            // deliberately to exercise the scheduler without persistence. v0.4.1 cleanup
            // candidate : gate this on a test-only flag, or remove if NO_OP injection in
            // tests can be eliminated. Not formally tracked in TECHNICAL_DEBT.md ; will
            // surface during v0.4.1 review.
            LOG.warning(
                    "TSA scheduler enabled but no TsaAnchorStore bean wired — using NO_OP."
                            + " Paid TSA tokens will be DISCARDED. Configure a real store"
                            + " (e.g. RocksDbTsaAnchorStore) before going to production.");
        }
        if (chainHeadSupplier == null || chainSeqSupplier == null) {
            LOG.warning(
                    "TSA scheduler enabled but chain head / seq supplier missing — scheduler"
                            + " will not tick (no head to anchor)");
            return;
        }
        exec =
                Executors.newSingleThreadScheduledExecutor(
                        r -> {
                            Thread t = new Thread(r, "carvetrace-tsa-scheduler");
                            t.setDaemon(true);
                            return t;
                        });
        long ms = Math.max(1L, interval.toMillis());
        exec.scheduleAtFixedRate(this::runOnce, ms, ms, TimeUnit.MILLISECONDS);
        LOG.info(
                "TSA scheduler started — cadence="
                        + props.cadence()
                        + " interval="
                        + interval
                        + " providers="
                        + props.providers().size());
    }

    @Override
    public void destroy() {
        if (exec != null) {
            exec.shutdownNow();
        }
    }

    // ---- Public hooks ----

    /**
     * Visible for tests — single tick of the scheduler.
     *
     * <p>Pre-commit audit P4 Layer-2 : wrap the inner body in {@code try/catch (Throwable)}.
     * {@link java.util.concurrent.ScheduledExecutorService#scheduleAtFixedRate} documents
     * that any uncaught exception <b>suppresses subsequent executions</b> of the task.
     * Without this wrap, a single persistence failure or unexpected runtime exception would
     * silently kill the scheduler thread — the metric counters would freeze at their last
     * value while paid tokens accumulated unanchored. The Throwable wrap keeps the executor
     * alive at all costs, logs the failure, and lets the next tick try again.
     */
    public void runOnce() {
        try {
            runOnceInner();
        } catch (Throwable t) {
            schedulerTickUncaught.increment();
            LOG.log(
                    Level.SEVERE,
                    "tsa.scheduler_tick_uncaught — scheduler kept alive ; investigate",
                    t);
        }
    }

    private void runOnceInner() {
        // Drain at most one retry first ; rest queue waits for next tick (avoid stampede).
        RetryEntry retry;
        synchronized (retryQueue) {
            retry = retryQueue.pollLast(); // most-recent retry first
        }
        if (retry != null) {
            attemptAnchor(retry.head(), retry.fromSeq(), retry.toSeq(), true);
            return;
        }

        if (chainHeadSupplier == null || chainSeqSupplier == null) {
            return;
        }
        byte[] head;
        long currentSeq;
        try {
            head = chainHeadSupplier.get();
            currentSeq = chainSeqSupplier.get();
        } catch (Exception e) {
            LOG.log(Level.WARNING, "chain head / seq lookup threw — skipping tick", e);
            return;
        }
        if (head == null || head.length != 32) {
            return; // chain not yet initialized
        }
        if (sameAsLast(head)) {
            return; // idempotent : skip when chain head unchanged since last anchor
        }
        long fromSeq = Math.max(0L, store.lastAnchoredChainSeq() + 1L);
        attemptAnchor(head, fromSeq, currentSeq, false);
    }

    /**
     * Synchronous mint-or-reuse called by {@code ReportCommand.doRun()} just before report
     * finalization. Returns the freshest anchor available — either re-used from the store if a
     * recent scheduled tick covers the report's chain_seq range, or a freshly-minted one for
     * the supplied range.
     *
     * <p>When the operator runs the CLI with cadence {@code ON_REPORT_ONLY}, this is the ONLY
     * code path that emits anchors — preserving ANCHOR_SIMPLIFICATION behaviour exactly.
     *
     * <p>Returns {@code null} when {@link CarveTimestampingProperties#reAnchorOnReport()} is
     * false AND no existing anchor exists. Caller decides whether to honour {@code
     * --allow-no-tsa}.
     */
    public TsaAnchor ensureFreshAnchorForReport(long reportFromSeq, long reportToSeq) {
        TsaAnchor latest = store.mostRecent();
        if (latest != null && !props.reAnchorOnReport()) {
            return latest;
        }
        if (latest != null) {
            Duration age = Duration.between(Instant.ofEpochMilli(latest.getAnchorTimeHlc()), clock.instant());
            Duration interval = props.effectiveInterval();
            if (interval != null) {
                long thresholdMillis =
                        (long) (interval.toMillis() * props.reAnchorThreshold());
                if (age.toMillis() < thresholdMillis) {
                    return latest; // fresh enough — reuse
                }
            }
        }
        // Mint fresh.
        byte[] head = chainHeadSupplier != null ? chainHeadSupplier.get() : null;
        if (head == null || head.length != 32) {
            return latest; // nothing to anchor ; return what we have (possibly null)
        }
        TsaAnchor minted = attemptAnchor(head, reportFromSeq, reportToSeq, false);
        return minted != null ? minted : latest;
    }

    // ---- Internals ----

    /**
     * Pre-commit audit P4 : split into two failure branches — QTSP failure (retryable, no
     * paid asset lost) and persist failure (CRITICAL, paid token cannot be re-fetched).
     * The persist branch logs the token DER bytes as hex so an operator can replay the
     * anchor manually once the underlying store issue is resolved.
     */
    private TsaAnchor attemptAnchor(byte[] head, long fromSeq, long toSeq, boolean isRetry) {
        if (tokenSource == null || props.providers().isEmpty()) {
            LOG.warning(
                    "TSA attempt skipped : no tokenSource or no providers configured (head="
                            + shortHex(head)
                            + ")");
            return null;
        }
        long start = System.nanoTime();
        TsaResult result;
        try {
            result = tokenSource.requestToken(head);
        } catch (TsaException e) {
            // QTSP failure — token NOT paid, safe to retry on the next tick.
            recordQtspFailure(head, fromSeq, toSeq, e);
            return null;
        }
        // From this line on, the token is PAID and held in `result`. Any failure must be loud
        // and the token bytes must be surfaced so an operator can attempt manual recovery.
        //
        // SERVICE_MODE TSA-hardening O1 — extract the qualification OID from the token's
        // signing cert (eIDAS QTST = "0.4.0.194112.1.1", FreeTSA = empty, others = the
        // policy OID for transparency). Best-effort metadata ; parse failure returns ""
        // and does NOT block the anchor from landing. Stored only on the report-side
        // TsaAnchor (NO chain-event schema_hash drift — Path A from the O1 RECON).
        String qualificationOid =
                TsaCertPolicyExtractor.extractQualificationOid(result.tokenDer());
        TsaAnchor anchor =
                TsaAnchor.newBuilder()
                        .setAnchorTimeHlc(clock.millis())
                        .setChainHeadAtAnchor(ByteString.copyFrom(head))
                        .setTsaTokenDer(ByteString.copyFrom(result.tokenDer()))
                        .setTsaProvider(result.provider())
                        .setCoversChainSeqFrom(fromSeq)
                        .setCoversChainSeqTo(toSeq)
                        .setQualificationOid(qualificationOid)
                        .build();
        try {
            store.persistFreshAnchor(anchor);
        } catch (RuntimeException persistFailure) {
            // CRITICAL : paid token cannot be persisted. We do NOT silently drop. Emit a
            // structured ERROR with the full token bytes hex-encoded so the operator can
            // replay the anchor manually (e.g. `carvetrace tsa replay-token --hex …`) once
            // the underlying persistence issue (disk full, RocksDB corruption, etc.) is
            // resolved. Retry-enqueue would mint a NEW token on the next tick (paid again),
            // so we intentionally do NOT re-enqueue here — the token is in the log line.
            persistFailures.increment();
            String tokenHex = hex(result.tokenDer());
            LOG.log(
                    Level.SEVERE,
                    "tsa.paid_token_persist_failed"
                            + " provider="
                            + result.provider()
                            + " covers="
                            + fromSeq
                            + ".."
                            + toSeq
                            + " head="
                            + shortHex(head)
                            + " token_der_hex="
                            + tokenHex
                            + " err="
                            + persistFailure.getMessage()
                            + " — token PAID but NOT persisted. Resolve the underlying store"
                            + " failure (commonly disk full or RocksDB corruption) then"
                            + " replay manually using the hex bytes above. Treat the token"
                            + " bytes as a paid asset.",
                    persistFailure);
            return null;
        }
        attemptsSuccess.increment();
        consecutiveFailures.set(0);
        lastSuccessAt.set(clock.instant());
        lastAnchoredHead.set(head.clone());
        anchorsThisLifecycle.incrementAndGet();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        LOG.fine(
                "TSA anchor minted via "
                        + result.provider()
                        + " covers="
                        + fromSeq
                        + ".."
                        + toSeq
                        + " elapsed_ms="
                        + elapsedMs
                        + (isRetry ? " (retry)" : ""));
        return anchor;
    }

    private void recordQtspFailure(byte[] head, long fromSeq, long toSeq, TsaException e) {
        int failures = consecutiveFailures.incrementAndGet();
        // The TsaClient is failover-aware — a TsaException here means EVERY configured
        // provider failed. We tag the per-provider counter as "primary" or "fallback"
        // best-effort based on how many providers exist ; tag granularity will refine in
        // Phase 03 dashboard.
        attemptsFailedPrimary.increment();
        if (props.providers().size() > 1) {
            attemptsFailedFallback.increment();
        }
        String primaryName = props.providers().isEmpty() ? "?" : props.providers().get(0).name();
        String fallbackName =
                props.providers().size() < 2 ? "(none)" : props.providers().get(1).name();
        String structuredMsg =
                "tsa.scheduled_anchor_failed"
                        + " primary_qtsp="
                        + primaryName
                        + " fallback_qtsp="
                        + fallbackName
                        + " attempt_at="
                        + clock.instant()
                        + " consecutive_failures="
                        + failures
                        + " head="
                        + shortHex(head)
                        + " covers="
                        + fromSeq
                        + ".."
                        + toSeq
                        + " err="
                        + e.getMessage();
        if (failures >= DEGRADED_THRESHOLD) {
            LOG.log(Level.SEVERE, structuredMsg + " status=DEGRADED");
        } else {
            LOG.warning(structuredMsg);
        }
        // Enqueue for retry next tick. Bounded LIFO with oldest evicted when full.
        synchronized (retryQueue) {
            if (retryQueue.size() >= RETRY_QUEUE_CAPACITY) {
                retryQueue.pollFirst(); // drop oldest
                retryEvictions.increment();
                LOG.warning(
                        "tsa.retry_queue_evicted oldest_entry_dropped capacity="
                                + RETRY_QUEUE_CAPACITY);
            }
            retryQueue.addLast(new RetryEntry(head.clone(), fromSeq, toSeq));
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private boolean sameAsLast(byte[] head) {
        byte[] prev = lastAnchoredHead.get();
        return prev != null && java.util.Arrays.equals(prev, head);
    }

    private static String shortHex(byte[] bytes) {
        if (bytes == null) return "(null)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(4, bytes.length); i++) {
            sb.append(String.format("%02x", bytes[i] & 0xff));
        }
        if (bytes.length > 4) sb.append("…");
        return sb.toString();
    }

    // ---- Inspection (used by dashboards, tests) ----

    public int consecutiveFailures() {
        return consecutiveFailures.get();
    }

    public int anchorsThisLifecycle() {
        return anchorsThisLifecycle.get();
    }

    public int retryQueueDepth() {
        synchronized (retryQueue) {
            return retryQueue.size();
        }
    }

    public Instant lastSuccessAt() {
        return lastSuccessAt.get();
    }

    /** Pre-commit audit P4.b — read-side accessor for the dedicated persist-failure counter. */
    public double persistFailureCount() {
        return persistFailures.count();
    }

    /**
     * Pre-commit audit P4.c — read-side accessor for the Layer-2 uncaught counter. Tests
     * use this to assert that the top-level Throwable wrap fired.
     */
    public double schedulerTickUncaughtCount() {
        return schedulerTickUncaught.count();
    }

    /** Status enum surfaced for the Phase 03 dashboard. */
    public Status status() {
        if (!props.enabled()) return Status.DISABLED;
        if (props.cadence() == Cadence.ON_REPORT_ONLY) return Status.ON_REPORT_ONLY;
        if (consecutiveFailures.get() >= DEGRADED_THRESHOLD) return Status.DEGRADED;
        return Status.ACTIVE;
    }

    public enum Status {
        DISABLED,
        ON_REPORT_ONLY,
        ACTIVE,
        DEGRADED
    }

    private record RetryEntry(byte[] head, long fromSeq, long toSeq) {}

    /** Visible for tests (and potentially dashboards) — coarse latency stats placeholder. */
    @SuppressWarnings("unused")
    private LongSummaryStatistics unusedLatencyPlaceholder() {
        return new LongSummaryStatistics(); // reserved for v0.4.1 latency tracking
    }

    /** Convenience overload : helper that gives the configured primary provider, if any. */
    public CarveTimestampingProperties.ProviderEndpoint primaryProvider() {
        return props.providers().isEmpty() ? null : props.providers().get(0);
    }
}
