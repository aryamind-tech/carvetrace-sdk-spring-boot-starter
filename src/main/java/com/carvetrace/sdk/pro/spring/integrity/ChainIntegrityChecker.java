/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.event.MultiPartyMode;
import com.carvetrace.verify.chain.ChainVerificationResult;
import com.carvetrace.verify.chain.ChainVerifier;
import com.carvetrace.verify.chain.MultiPartySignatureVerifier;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Orchestrates self-verification of a producer's chain by invoking {@link ChainVerifier} against an
 * iterator supplied by the application. Exposes both a full-chain check and a range-limited check.
 *
 * <p>Architectural note (CARVETRACE.SELFVERIFY.WIRE) : the original work order specified injection
 * of a {@code ProducerContext} bean, but the starter does not auto-wire {@code ProducerContext}
 * (only {@code CarveRuntime} is built, and it does not expose an events iterator). To stay consistent
 * with the established pattern at
 * {@code com.carvetrace.sdk.pro.spring.tsa.CarveTsaAutoConfiguration}, this checker depends on an
 * application-supplied {@code Supplier<Iterator<CarveEvent>>} bean qualified
 * {@code carveTraceChainEventsSupplier}. Applications that need self-verification provide this
 * bean ; absent the bean, the auto-configuration registers nothing.
 *
 * <p>Metrics, when a {@link MeterRegistry} bean is present :
 *
 * <ul>
 *   <li>{@code carvetrace_chain_integrity_check_total{outcome=pass|fail|error}} — Counter
 *   <li>{@code carvetrace_chain_integrity_check_duration_seconds} — Timer
 *   <li>{@code carvetrace_chain_integrity_events_checked_total} — Counter
 *   <li>{@code carvetrace_chain_integrity_last_check_timestamp_seconds} — Gauge (epoch seconds)
 *   <li>{@code carvetrace_chain_integrity_divergence_seq} — Gauge (-1 if no divergence)
 * </ul>
 */
public class ChainIntegrityChecker {

    private static final Logger LOG = Logger.getLogger(ChainIntegrityChecker.class.getName());

    private final Supplier<Iterator<CarveEvent>> chainEventsSupplier;
    private final MeterRegistry meterRegistry;
    private final ApplicationEventPublisher eventPublisher;
    // v0.2.6 — optional. When present, multi-party events are re-verified after the chain
    // cascade pass. Null disables multi-party verification (the v0.2.4 surface).
    private final Function<byte[], PublicKey> publicKeyByFingerprint;

    private final Counter passCounter;
    private final Counter failCounter;
    private final Counter errorCounter;
    private final Counter eventsCheckedCounter;
    private final Counter multiPartyValidCounter;
    private final Counter multiPartyInvalidCounter;
    private final Timer checkTimer;
    private final AtomicLong lastCheckTimestampSeconds = new AtomicLong(0);
    private final AtomicLong lastDivergenceSeq = new AtomicLong(-1);

    public ChainIntegrityChecker(
            Supplier<Iterator<CarveEvent>> chainEventsSupplier,
            MeterRegistry meterRegistry,
            ApplicationEventPublisher eventPublisher) {
        this(chainEventsSupplier, meterRegistry, eventPublisher, null);
    }

    public ChainIntegrityChecker(
            Supplier<Iterator<CarveEvent>> chainEventsSupplier,
            MeterRegistry meterRegistry,
            ApplicationEventPublisher eventPublisher,
            Function<byte[], PublicKey> publicKeyByFingerprint) {
        this.chainEventsSupplier = chainEventsSupplier;
        this.meterRegistry = meterRegistry != null ? meterRegistry : new SimpleMeterRegistry();
        this.eventPublisher = eventPublisher;
        this.publicKeyByFingerprint = publicKeyByFingerprint;
        this.passCounter =
                Counter.builder("carvetrace_chain_integrity_check_total")
                        .tag("outcome", "pass")
                        .register(this.meterRegistry);
        this.failCounter =
                Counter.builder("carvetrace_chain_integrity_check_total")
                        .tag("outcome", "fail")
                        .register(this.meterRegistry);
        this.errorCounter =
                Counter.builder("carvetrace_chain_integrity_check_total")
                        .tag("outcome", "error")
                        .register(this.meterRegistry);
        this.eventsCheckedCounter =
                Counter.builder("carvetrace_chain_integrity_events_checked_total")
                        .register(this.meterRegistry);
        this.multiPartyValidCounter =
                Counter.builder("carvetrace_chain_multiparty_check_total")
                        .tag("outcome", "valid")
                        .register(this.meterRegistry);
        this.multiPartyInvalidCounter =
                Counter.builder("carvetrace_chain_multiparty_check_total")
                        .tag("outcome", "invalid")
                        .register(this.meterRegistry);
        this.checkTimer =
                Timer.builder("carvetrace_chain_integrity_check_duration_seconds")
                        .register(this.meterRegistry);
        this.meterRegistry.gauge(
                "carvetrace_chain_integrity_last_check_timestamp_seconds",
                lastCheckTimestampSeconds,
                AtomicLong::doubleValue);
        this.meterRegistry.gauge(
                "carvetrace_chain_integrity_divergence_seq",
                lastDivergenceSeq,
                AtomicLong::doubleValue);
    }

    /** Full chain check from genesis. */
    public IntegrityCheckResult check() {
        return runCheck(EventHash.GENESIS, 0L, Long.MAX_VALUE);
    }

    /**
     * Range-limited check. {@code fromSeq} is the zero-based index of the first event to verify ;
     * {@code toSeq} is exclusive. The supplied {@code expectedParent} must be the hash of the event
     * at index {@code fromSeq - 1}, or {@link EventHash#GENESIS} when {@code fromSeq == 0}.
     */
    public IntegrityCheckResult checkRange(long fromSeq, long toSeq, EventHash expectedParent) {
        return runCheck(expectedParent, fromSeq, toSeq);
    }

    private IntegrityCheckResult runCheck(EventHash expectedParent, long fromSeq, long toSeq) {
        Instant startedAt = Instant.now();
        long start = System.nanoTime();
        try {
            Iterator<CarveEvent> it = chainEventsSupplier.get();
            // Skip events before fromSeq (without verifying — caller asserts expectedParent).
            long skipped = 0;
            while (skipped < fromSeq && it.hasNext()) {
                it.next();
                skipped++;
            }
            if (skipped < fromSeq) {
                Duration d = Duration.ofNanos(System.nanoTime() - start);
                return recordError(
                        "chain has only " + skipped + " events, fromSeq=" + fromSeq, d, startedAt);
            }
            // Window the iterator to [fromSeq, toSeq).
            long max = Math.max(0L, toSeq - fromSeq);
            Iterator<CarveEvent> windowed = new BoundedIterator(it, max);
            // v0.2.6 — capture events into a list so the multi-party pass can re-walk them
            // when a key resolver is wired. v0.2.x deferrals : also remember the last event
            // seen so the scheduler can persist its watermark.
            java.util.List<CarveEvent> snapshot =
                    publicKeyByFingerprint == null ? null : new java.util.ArrayList<>();
            java.util.concurrent.atomic.AtomicReference<CarveEvent> lastEventSeen =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Iterator<CarveEvent> instrumented =
                    tapping(
                            windowed,
                            ev -> {
                                lastEventSeen.set(ev);
                                if (snapshot != null) snapshot.add(ev);
                            });
            ChainVerificationResult vr = ChainVerifier.verify(instrumented, expectedParent);
            Duration d = Duration.ofNanos(System.nanoTime() - start);
            if (vr instanceof ChainVerificationResult.Verified v) {
                IntegrityCheckResult base = recordPass(v.eventCount(), d, startedAt);
                CarveEvent last = lastEventSeen.get();
                if (last != null) {
                    base = base.withTip(fromSeq + v.eventCount() - 1, last.hash());
                }
                if (snapshot != null) {
                    return verifyMultiParty(base, snapshot, fromSeq);
                }
                return base;
            }
            ChainVerificationResult.Failed f = (ChainVerificationResult.Failed) vr;
            long absoluteSeq = fromSeq + f.eventIndex();
            return recordFail(absoluteSeq, f.eventIndex(), f.reason(), d, startedAt);
        } catch (RuntimeException e) {
            Duration d = Duration.ofNanos(System.nanoTime() - start);
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            LOG.log(Level.WARNING, "chain integrity check threw: " + msg, e);
            return recordError(msg, d, startedAt);
        }
    }

    private IntegrityCheckResult recordPass(long eventsChecked, Duration d, Instant at) {
        passCounter.increment();
        eventsCheckedCounter.increment(eventsChecked);
        checkTimer.record(d);
        lastCheckTimestampSeconds.set(at.getEpochSecond());
        lastDivergenceSeq.set(-1);
        return IntegrityCheckResult.pass(eventsChecked, d, at);
    }

    private IntegrityCheckResult recordFail(
            long absoluteSeq, long eventsChecked, String reason, Duration d, Instant at) {
        failCounter.increment();
        eventsCheckedCounter.increment(eventsChecked);
        checkTimer.record(d);
        lastCheckTimestampSeconds.set(at.getEpochSecond());
        lastDivergenceSeq.set(absoluteSeq);
        IntegrityCheckResult r =
                IntegrityCheckResult.fail(eventsChecked, absoluteSeq, reason, d, at);
        LOG.severe(
                "CHAIN INTEGRITY DIVERGENCE at seq="
                        + absoluteSeq
                        + " reason="
                        + reason
                        + " (checked "
                        + eventsChecked
                        + " events in "
                        + d.toMillis()
                        + "ms)");
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new ChainIntegrityDivergenceEvent(this, r));
        }
        return r;
    }

    private IntegrityCheckResult recordError(String reason, Duration d, Instant at) {
        errorCounter.increment();
        checkTimer.record(d);
        lastCheckTimestampSeconds.set(at.getEpochSecond());
        return IntegrityCheckResult.error(reason, d, at);
    }

    private static Iterator<CarveEvent> tapping(
            Iterator<CarveEvent> delegate, java.util.function.Consumer<CarveEvent> tap) {
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return delegate.hasNext();
            }

            @Override
            public CarveEvent next() {
                CarveEvent e = delegate.next();
                tap.accept(e);
                return e;
            }
        };
    }

    private IntegrityCheckResult verifyMultiParty(
            IntegrityCheckResult base, java.util.List<CarveEvent> events, long fromSeq) {
        long checked = 0;
        for (int i = 0; i < events.size(); i++) {
            CarveEvent ev = events.get(i);
            if (ev.multiPartyMode() == MultiPartyMode.NONE) continue;
            checked++;
            MultiPartySignatureVerifier.MultiPartyVerificationResult r =
                    MultiPartySignatureVerifier.verify(ev, publicKeyByFingerprint);
            if (!r.verified()) {
                multiPartyInvalidCounter.increment();
                long absoluteSeq = fromSeq + i;
                MultiPartySignatureVerifier.MultiPartyVerificationResult.Failed f =
                        (MultiPartySignatureVerifier.MultiPartyVerificationResult.Failed) r;
                String reason =
                        "multi-party signature failure at seq="
                                + absoluteSeq
                                + " : "
                                + f.reason();
                LOG.severe("CHAIN MULTI-PARTY DIVERGENCE " + reason);
                // Multi-party failure invalidates the tip so the scheduler will NOT persist
                // a watermark past the divergence point.
                IntegrityCheckResult withMp =
                        base.withMultiParty(checked, false, reason).withTip(-1L, null);
                if (eventPublisher != null) {
                    eventPublisher.publishEvent(new ChainIntegrityDivergenceEvent(this, withMp));
                }
                return withMp;
            }
            multiPartyValidCounter.increment();
        }
        return base.withMultiParty(checked, true, null);
    }

    private static final class BoundedIterator implements Iterator<CarveEvent> {
        private final Iterator<CarveEvent> delegate;
        private final long max;
        private long emitted;

        BoundedIterator(Iterator<CarveEvent> delegate, long max) {
            this.delegate = delegate;
            this.max = max;
        }

        @Override
        public boolean hasNext() {
            return emitted < max && delegate.hasNext();
        }

        @Override
        public CarveEvent next() {
            CarveEvent e = delegate.next();
            emitted++;
            return e;
        }
    }
}
