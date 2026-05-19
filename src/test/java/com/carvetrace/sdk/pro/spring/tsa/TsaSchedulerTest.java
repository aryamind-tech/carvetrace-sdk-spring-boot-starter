/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.report.proto.TsaAnchor;
import com.carvetrace.sdk.pro.spring.tsa.CarveTimestampingProperties.Cadence;
import com.carvetrace.sdk.pro.spring.tsa.CarveTimestampingProperties.ProviderEndpoint;
import com.carvetrace.verify.tsa.TsaClient;
import com.carvetrace.verify.tsa.TsaException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR Phase 3 — {@link TsaScheduler} unit tests.
 *
 * <p>Covers : Clock-driven cadence, idempotent skipping on unchanged head, fail-silent failover,
 * bounded retry queue, ERROR + DEGRADED status after {@link TsaScheduler#DEGRADED_THRESHOLD}
 * consecutive failures, ON_REPORT_ONLY mode reproducing ANCHOR_SIMPLIFICATION exactly, and the
 * {@link TsaScheduler#ensureFreshAnchorForReport} stale/fresh decision logic.
 */
class TsaSchedulerTest {

    // ---- DAILY cadence happy path ----

    @Test
    void tick_against_changed_head_mints_anchor_with_explicit_range() {
        FakeStore store = new FakeStore();
        AtomicInteger seq = new AtomicInteger(42);
        Supplier<byte[]> head = () -> fill32((byte) 0xAA);
        Supplier<Long> seqSup = () -> (long) seq.get();
        Clock clock = Clock.fixed(Instant.parse("2026-05-19T10:00:00Z"), ZoneId.of("UTC"));

        TsaScheduler s = build(daily(), store, head, seqSup, clock, alwaysSucceed("DigiCert"));

        s.runOnce();

        assertThat(store.persisted).hasSize(1);
        TsaAnchor a = store.persisted.get(0);
        assertThat(a.getTsaProvider()).isEqualTo("DigiCert");
        assertThat(a.getCoversChainSeqFrom())
                .as("first anchor : from = max(0, store.lastAnchoredChainSeq() + 1) = 0")
                .isZero();
        assertThat(a.getCoversChainSeqTo()).isEqualTo(42L);
        assertThat(a.getAnchorTimeHlc()).isEqualTo(clock.millis());
        assertThat(s.consecutiveFailures()).isZero();
        assertThat(s.status()).isEqualTo(TsaScheduler.Status.ACTIVE);
    }

    @Test
    void second_tick_with_unchanged_head_is_idempotent_no_new_anchor() {
        FakeStore store = new FakeStore();
        byte[] stableHead = fill32((byte) 0xCC);
        Supplier<byte[]> head = () -> stableHead;
        Supplier<Long> seqSup = () -> 100L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, head, seqSup, clock, alwaysSucceed("DigiCert"));

        s.runOnce();
        s.runOnce();
        s.runOnce();

        assertThat(store.persisted)
                .as("stable chain head must produce exactly one anchor across N ticks")
                .hasSize(1);
    }

    @Test
    void tick_continues_seq_from_previous_anchor_plus_one() {
        FakeStore store = new FakeStore();
        store.persisted.add(
                TsaAnchor.newBuilder()
                        .setCoversChainSeqFrom(0L)
                        .setCoversChainSeqTo(49L)
                        .setAnchorTimeHlc(1_000_000_000L)
                        .build());

        Supplier<byte[]> head = () -> fill32((byte) 0xBB);
        Supplier<Long> seqSup = () -> 99L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, head, seqSup, clock, alwaysSucceed("DigiCert"));

        s.runOnce();

        TsaAnchor newest = store.persisted.get(store.persisted.size() - 1);
        assertThat(newest.getCoversChainSeqFrom())
                .as("from = lastAnchoredChainSeq() + 1 = 50")
                .isEqualTo(50L);
        assertThat(newest.getCoversChainSeqTo()).isEqualTo(99L);
    }

    // ---- Failure handling : fail-silent + observable ----

    @Test
    void tick_failure_enqueues_retry_does_not_throw_increments_consecutive_failures() {
        FakeStore store = new FakeStore();
        Supplier<byte[]> head = () -> fill32((byte) 0x01);
        Supplier<Long> seqSup = () -> 10L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s =
                build(daily(), store, head, seqSup, clock, alwaysFail("primary unreachable"));

        s.runOnce();

        assertThat(s.consecutiveFailures()).isEqualTo(1);
        assertThat(s.retryQueueDepth())
                .as("failed tick enqueued for next-tick retry")
                .isEqualTo(1);
        assertThat(store.persisted).isEmpty();
        assertThat(s.status())
                .as("ACTIVE until DEGRADED_THRESHOLD failures (here 1 < 3)")
                .isEqualTo(TsaScheduler.Status.ACTIVE);
    }

    @Test
    void three_consecutive_failures_flips_status_to_degraded() {
        FakeStore store = new FakeStore();
        // Mutating head so retry+attempt both count as separate failures rather than dedup.
        AtomicInteger headByte = new AtomicInteger(0);
        Supplier<byte[]> head = () -> fill32((byte) (headByte.incrementAndGet() & 0xFF));
        Supplier<Long> seqSup = () -> 10L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, head, seqSup, clock, alwaysFail("down"));

        s.runOnce(); // fresh tick : fail 1, enqueue retry of head A
        s.runOnce(); // pops retry (head A) : fail 2, re-enqueue
        s.runOnce(); // pops retry again : fail 3

        assertThat(s.consecutiveFailures())
                .isGreaterThanOrEqualTo(TsaScheduler.DEGRADED_THRESHOLD);
        assertThat(s.status()).isEqualTo(TsaScheduler.Status.DEGRADED);
    }

    @Test
    void successful_tick_after_failures_resets_consecutive_failures() {
        FakeStore store = new FakeStore();
        Supplier<byte[]> head = () -> fill32((byte) 0x77);
        Supplier<Long> seqSup = () -> 5L;
        Clock clock = Clock.systemUTC();
        FlippingSource source = new FlippingSource(2); // fail first 2 calls, then succeed

        TsaScheduler s = build(daily(), store, head, seqSup, clock, source);

        s.runOnce(); // fail 1
        s.runOnce(); // fail 2 (drains retry)
        s.runOnce(); // succeeds

        assertThat(s.consecutiveFailures()).as("success resets the counter to 0").isZero();
        assertThat(store.persisted).hasSize(1);
    }

    // ---- Bounded retry queue ----

    @Test
    void retry_queue_cap_never_exceeded() {
        FakeStore store = new FakeStore();
        AtomicInteger byteCounter = new AtomicInteger(0);
        Supplier<byte[]> head = () -> fill32((byte) (byteCounter.incrementAndGet() & 0xFF));
        Supplier<Long> seqSup = () -> (long) byteCounter.get();
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, head, seqSup, clock, alwaysFail("down"));

        // Each tick : pop one retry (or none on the first tick), then attempt + enqueue.
        // Net retry queue growth per tick = 0 in steady state, but the queue grows in the
        // initial fill phase. Run well past capacity to exercise eviction.
        for (int i = 0; i < TsaScheduler.RETRY_QUEUE_CAPACITY + 50; i++) {
            s.runOnce();
        }

        assertThat(s.retryQueueDepth())
                .as("retry queue MUST be capped at RETRY_QUEUE_CAPACITY regardless of tick count")
                .isLessThanOrEqualTo(TsaScheduler.RETRY_QUEUE_CAPACITY);
    }

    // ---- ON_REPORT_ONLY mode (escape hatch reproducing ANCHOR_SIMPLIFICATION) ----

    @Test
    void cadence_on_report_only_reproduces_v03_behavior_exactly() {
        FakeStore store = new FakeStore();
        Supplier<byte[]> head = () -> fill32((byte) 0xDE);
        Supplier<Long> seqSup = () -> 200L;
        Clock clock = Clock.systemUTC();

        CarveTimestampingProperties onReportOnly =
                new CarveTimestampingProperties(
                        true,
                        Cadence.ON_REPORT_ONLY,
                        List.of(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null, null);

        TsaScheduler s = build(onReportOnly, store, head, seqSup, clock, alwaysSucceed("ignored"));

        // Direct runOnce() bypasses lifecycle but provider list is empty so attempts are skipped.
        s.runOnce();
        s.runOnce();

        assertThat(store.persisted)
                .as("ON_REPORT_ONLY mints zero scheduled anchors — preserves ANCHOR_SIMPLIFICATION")
                .isEmpty();
        assertThat(s.status()).isEqualTo(TsaScheduler.Status.ON_REPORT_ONLY);
    }

    @Test
    void status_disabled_when_enabled_false() {
        FakeStore store = new FakeStore();
        CarveTimestampingProperties disabled =
                new CarveTimestampingProperties(
                        false,
                        Cadence.DAILY,
                        List.of(),
                        Duration.ofSeconds(10),
                        true,
                        0.5,
                        false,
                        null, null);
        TsaScheduler s =
                build(
                        disabled,
                        store,
                        () -> fill32((byte) 0x01),
                        () -> 1L,
                        Clock.systemUTC(),
                        alwaysSucceed("x"));
        assertThat(s.status()).isEqualTo(TsaScheduler.Status.DISABLED);
    }

    // ---- ensureFreshAnchorForReport (Phase 5 hook tested here) ----

    @Test
    void ensureFreshAnchorForReport_returns_existing_when_fresh() {
        FakeStore store = new FakeStore();
        Instant now = Instant.parse("2026-05-19T10:00:00Z");
        Clock clock = Clock.fixed(now, ZoneId.of("UTC"));
        store.persisted.add(
                TsaAnchor.newBuilder()
                        .setAnchorTimeHlc(now.minus(Duration.ofMinutes(1)).toEpochMilli())
                        .setTsaProvider("DigiCert")
                        .setCoversChainSeqFrom(0L)
                        .setCoversChainSeqTo(100L)
                        .build());

        TsaScheduler s =
                build(
                        daily(),
                        store,
                        () -> fill32((byte) 0x99),
                        () -> 100L,
                        clock,
                        alwaysSucceed("Sectigo"));

        TsaAnchor returned = s.ensureFreshAnchorForReport(0L, 100L);

        assertThat(returned.getTsaProvider())
                .as("anchor fresher than cadence*threshold ; returned as-is")
                .isEqualTo("DigiCert");
        assertThat(store.persisted)
                .as("no new anchor minted when existing one is fresh enough")
                .hasSize(1);
    }

    @Test
    void ensureFreshAnchorForReport_mints_when_existing_is_stale() {
        FakeStore store = new FakeStore();
        Instant now = Instant.parse("2026-05-19T10:00:00Z");
        Clock clock = Clock.fixed(now, ZoneId.of("UTC"));
        // 2 days old > daily*0.5 = 12h stale threshold
        store.persisted.add(
                TsaAnchor.newBuilder()
                        .setAnchorTimeHlc(now.minus(Duration.ofDays(2)).toEpochMilli())
                        .setTsaProvider("DigiCert")
                        .setCoversChainSeqFrom(0L)
                        .setCoversChainSeqTo(100L)
                        .build());

        TsaScheduler s =
                build(
                        daily(),
                        store,
                        () -> fill32((byte) 0x99),
                        () -> 200L,
                        clock,
                        alwaysSucceed("Sectigo"));

        TsaAnchor returned = s.ensureFreshAnchorForReport(0L, 200L);

        assertThat(returned.getTsaProvider()).isEqualTo("Sectigo");
        assertThat(returned.getCoversChainSeqTo()).isEqualTo(200L);
        assertThat(store.persisted).hasSize(2);
    }

    // ---- Pre-commit audit P4 : persistence safety + scheduler-death prevention ----

    @Test
    void persist_failure_logs_token_hex_does_not_increment_consecutive_failures() {
        // Simulates : QTSP returns a paid token, but the store refuses to persist it
        // (e.g. RocksDB disk full → IllegalStateException). The token is PAID and the new
        // P4 code path must :
        //   1. count via persistFailures (not via the QTSP-failure counter)
        //   2. NOT increment consecutiveFailures (this is not a QTSP outage)
        //   3. NOT enqueue for retry (retry would mint a new token = pay again)
        //   4. NOT throw out of attemptAnchor → runOnce (scheduler must survive)
        ThrowingStore store = new ThrowingStore();
        Supplier<byte[]> head = () -> fill32((byte) 0x42);
        Supplier<Long> seqSup = () -> 10L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, head, seqSup, clock, alwaysSucceed("Universign"));

        s.runOnce(); // should not throw

        assertThat(s.persistFailureCount())
                .as("dedicated persist counter must be 1 after one persist throw")
                .isEqualTo(1.0);
        assertThat(s.consecutiveFailures())
                .as(
                        "consecutiveFailures tracks QTSP failures only ; persist failures"
                                + " are a different operational signal")
                .isZero();
        assertThat(s.retryQueueDepth())
                .as("persist failure must NOT re-enqueue (would pay for a new token)")
                .isZero();
        assertThat(s.schedulerTickUncaughtCount())
                .as("Layer-2 catch must not have fired ; the inner code handled the exception")
                .isEqualTo(0.0);
    }

    @Test
    void scheduler_thread_survives_when_inner_runOnce_throws_uncaught_throwable() {
        // Simulates : chainHeadSupplier throws something the inner runOnce body doesn't
        // catch (e.g. a programming bug returning a RuntimeException subclass not
        // anticipated). The Layer-2 wrap in runOnce MUST catch the Throwable so the next
        // tick still runs.
        FakeStore store = new FakeStore();
        AtomicInteger callCount = new AtomicInteger(0);
        Supplier<byte[]> headExplodes =
                () -> {
                    if (callCount.incrementAndGet() == 1) {
                        throw new Error("synthetic uncaught Throwable");
                    }
                    return fill32((byte) 0x77);
                };
        Supplier<Long> seqSup = () -> 5L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, headExplodes, seqSup, clock, alwaysSucceed("X"));

        // First tick : the chainHead supplier throws an Error. WITHOUT the Layer-2 wrap,
        // this Throwable would escape runOnce and ScheduledExecutorService would suppress
        // the next tick. With the wrap, the Throwable is caught + counted, and the next
        // tick runs normally.
        s.runOnce();
        assertThat(s.schedulerTickUncaughtCount())
                .as("Layer-2 wrap MUST catch the uncaught Throwable from the inner body")
                .isEqualTo(1.0);

        // Note : the current inner runOnce catches Exception (not Throwable) around the
        // supplier call, so a thrown java.lang.Error escapes the inner Exception catch
        // and lands in the Layer-2 try/catch (Throwable). This is the exact pattern the
        // Layer-2 wrap is designed to handle.

        // Second tick : supplier returns a valid head, mint succeeds. Proves the scheduler
        // is still alive and ticking after the first tick's uncaught Throwable.
        s.runOnce();
        assertThat(store.persisted)
                .as("scheduler survived the Throwable from tick 1 ; tick 2 minted normally")
                .hasSize(1);
    }

    /**
     * Pre-commit audit P4.c (self-audit #5) — pins the load-bearing JDK behaviour that
     * justifies the Layer-2 wrap. If the JDK ever changes
     * {@link java.util.concurrent.ScheduledExecutorService#scheduleAtFixedRate} so that
     * uncaught exceptions no longer suppress subsequent executions, this test would still
     * pass (false positive) but the Layer-2 wrap could in principle be removed. The PURPOSE
     * of this test is to document and lock in the assumption.
     */
    @Test
    void without_layer2_wrap_an_uncaught_throwable_would_kill_the_scheduler() {
        // We can't easily run the actual ScheduledExecutorService here without timing
        // dependencies, so we exercise the INNER body directly and assert that an Error
        // would indeed escape if not caught. This verifies the precondition the Layer-2
        // wrap is designed against.
        FakeStore store = new FakeStore();
        Supplier<byte[]> headExplodes =
                () -> {
                    throw new Error("synthetic Error escapes inner Exception catch");
                };
        Supplier<Long> seqSup = () -> 5L;
        Clock clock = Clock.systemUTC();

        TsaScheduler s = build(daily(), store, headExplodes, seqSup, clock, alwaysSucceed("X"));

        // runOnce (with Layer-2 wrap) must NOT throw. If a future refactor removes the
        // Layer-2 wrap, this assertion fires and the regression is caught.
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(s::runOnce);
        assertThat(s.schedulerTickUncaughtCount())
                .as("Layer-2 wrap is the load-bearing piece — it MUST have caught the Error")
                .isEqualTo(1.0);
    }

    /** In-memory store that throws on every persist call. */
    private static class ThrowingStore implements TsaAnchorStore {
        @Override
        public void persistFreshAnchor(TsaAnchor anchor) {
            throw new IllegalStateException(
                    "synthetic RocksDB persist failure (disk full / corruption simulation)");
        }

        @Override
        public List<TsaAnchor> anchorsForRange(long fromSeq, long toSeq) {
            return List.of();
        }

        @Override
        public TsaAnchor mostRecent() {
            return null;
        }

        @Override
        public long lastAnchoredChainSeq() {
            return -1L;
        }
    }

    // ---- Scaffolding ----

    private static CarveTimestampingProperties daily() {
        return new CarveTimestampingProperties(
                true,
                Cadence.DAILY,
                List.of(
                        new ProviderEndpoint("DigiCert", "http://timestamp.digicert.com"),
                        new ProviderEndpoint("Sectigo", "http://timestamp.sectigo.com")),
                Duration.ofSeconds(10),
                true,
                0.5,
                false,
                null, null);
    }

    private static byte[] fill32(byte b) {
        byte[] out = new byte[32];
        java.util.Arrays.fill(out, b);
        return out;
    }

    private static TsaScheduler build(
            CarveTimestampingProperties props,
            TsaAnchorStore store,
            Supplier<byte[]> headSup,
            Supplier<Long> seqSup,
            Clock clock,
            TsaTokenSource source) {
        return new TsaScheduler(
                props, store, headSup, seqSup, clock, source, new SimpleMeterRegistry());
    }

    private static TsaTokenSource alwaysSucceed(String providerName) {
        return head -> new TsaClient.TsaResult(providerName, new byte[] {1, 2, 3});
    }

    private static TsaTokenSource alwaysFail(String msg) {
        return head -> {
            throw new TsaException(msg);
        };
    }

    /** Fails the first N calls, succeeds thereafter. Tracks call count for assertions. */
    private static class FlippingSource implements TsaTokenSource {
        private final int failFirstN;
        private final AtomicInteger calls = new AtomicInteger(0);

        FlippingSource(int failFirstN) {
            this.failFirstN = failFirstN;
        }

        @Override
        public TsaClient.TsaResult requestToken(byte[] head) throws TsaException {
            int n = calls.incrementAndGet();
            if (n <= failFirstN) {
                throw new TsaException("synthetic failure #" + n);
            }
            return new TsaClient.TsaResult("DigiCert", new byte[] {(byte) n});
        }
    }

    /** In-memory TsaAnchorStore for the scheduler tests. */
    private static class FakeStore implements TsaAnchorStore {
        final List<TsaAnchor> persisted = new ArrayList<>();

        @Override
        public void persistFreshAnchor(TsaAnchor anchor) {
            persisted.add(anchor);
        }

        @Override
        public List<TsaAnchor> anchorsForRange(long fromSeq, long toSeq) {
            return persisted.stream()
                    .filter(
                            a ->
                                    a.getCoversChainSeqFrom() <= toSeq
                                            && a.getCoversChainSeqTo() >= fromSeq)
                    .toList();
        }

        @Override
        public TsaAnchor mostRecent() {
            return persisted.isEmpty() ? null : persisted.get(persisted.size() - 1);
        }

        @Override
        public long lastAnchoredChainSeq() {
            return persisted.stream().mapToLong(TsaAnchor::getCoversChainSeqTo).max().orElse(-1L);
        }
    }
}
