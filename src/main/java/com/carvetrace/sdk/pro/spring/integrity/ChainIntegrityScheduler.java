/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import com.carvetrace.protocol.event.EventHash;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Background runner that invokes {@link ChainIntegrityChecker} at the configured fixed delay.
 *
 * <p>v0.2.x deferrals — incremental persistence wired through an {@link IntegrityStateStore} :
 *
 * <ul>
 *   <li>Boot : if {@code carvetrace.integrity.full-check-on-startup=true} (default) the first
 *       tick is always a full check from genesis ; otherwise the scheduler asks the state store for
 *       the previous watermark and runs an incremental check from there.
 *   <li>Every successful tick persists {@code (lastCheckedSeq, lastCheckedHash, lastCheckedAt)}
 *       via the state store.
 *   <li>Default store is {@link InMemoryIntegrityStateStore} — restarts re-walk the full chain.
 *       Applications that want crash-safe resume supply a persistent {@link IntegrityStateStore}
 *       bean (typically RocksDB-backed).
 * </ul>
 *
 * <p>If {@code carvetrace.integrity.fail-fast-on-divergence=true} and a FAIL surfaces, the
 * scheduler invokes {@link ConfigurableApplicationContext#close()}.
 */
public class ChainIntegrityScheduler implements InitializingBean, DisposableBean {

    private static final Logger LOG = Logger.getLogger(ChainIntegrityScheduler.class.getName());

    private final ChainIntegrityChecker checker;
    private final CarveIntegrityProperties props;
    private final ConfigurableApplicationContext applicationContext;
    private final IntegrityStateStore stateStore;
    private final AtomicReference<IntegrityCheckResult> lastResult = new AtomicReference<>();
    private final AtomicReference<Boolean> firstTickDone = new AtomicReference<>(false);
    private ScheduledExecutorService exec;

    public ChainIntegrityScheduler(
            ChainIntegrityChecker checker,
            CarveIntegrityProperties props,
            ConfigurableApplicationContext applicationContext) {
        this(checker, props, applicationContext, new InMemoryIntegrityStateStore());
    }

    public ChainIntegrityScheduler(
            ChainIntegrityChecker checker,
            CarveIntegrityProperties props,
            ConfigurableApplicationContext applicationContext,
            IntegrityStateStore stateStore) {
        this.checker = checker;
        this.props = props;
        this.applicationContext = applicationContext;
        this.stateStore = stateStore;
    }

    public IntegrityCheckResult lastResult() {
        return lastResult.get();
    }

    /** Visible for tests. */
    IntegrityStateStore stateStore() {
        return stateStore;
    }

    /** Invoked manually by tests, by REST `/api/v1/integrity/check`, and by the scheduler. */
    public IntegrityCheckResult runOnce() {
        IntegrityCheckResult r = pickStrategyAndRun();
        firstTickDone.set(true);
        lastResult.set(r);
        if (r.outcome() == IntegrityCheckResult.Status.PASS && r.tipHash() != null) {
            stateStore.save(
                    new IntegrityStateStore.State(r.tipSeq(), r.tipHash(), r.checkedAt()));
        }
        if (props.failFastOnDivergence() && r.outcome() == IntegrityCheckResult.Status.FAIL) {
            LOG.severe(
                    "fail-fast-on-divergence=true : closing ApplicationContext after FAIL at seq="
                            + r.firstDivergenceSeq());
            applicationContext.close();
        }
        return r;
    }

    private IntegrityCheckResult pickStrategyAndRun() {
        boolean isFirstTick = !firstTickDone.get();
        if (isFirstTick && props.fullCheckOnStartup()) {
            LOG.info("Integrity scheduler : full check on startup (default policy)");
            return checker.check();
        }
        Optional<IntegrityStateStore.State> previous = stateStore.load();
        if (previous.isEmpty()) {
            LOG.info("Integrity scheduler : no persisted watermark — running full check");
            return checker.check();
        }
        IntegrityStateStore.State s = previous.get();
        long from = s.lastCheckedSeq() + 1;
        EventHash expectedParent = s.lastCheckedHash() == null ? EventHash.GENESIS : s.lastCheckedHash();
        LOG.info(
                "Integrity scheduler : resuming incremental check from seq="
                        + from
                        + " (previous lastCheckedAt="
                        + s.lastCheckedAt()
                        + ")");
        return checker.checkRange(from, Long.MAX_VALUE, expectedParent);
    }

    @Override
    public void afterPropertiesSet() {
        exec =
                Executors.newSingleThreadScheduledExecutor(
                        r -> {
                            Thread t = new Thread(r, "carvetrace-integrity");
                            t.setDaemon(true);
                            return t;
                        });
        long delayMs = Math.max(1_000L, props.checkIntervalMs());
        long initialDelay = props.fullCheckOnStartup() ? 0L : delayMs;
        exec.scheduleWithFixedDelay(
                () -> {
                    try {
                        runOnce();
                    } catch (Exception e) {
                        LOG.log(
                                Level.WARNING,
                                "chain integrity check failed (will retry next interval): "
                                        + e.getMessage(),
                                e);
                    }
                },
                initialDelay,
                delayMs,
                TimeUnit.MILLISECONDS);
        // Sanity log for the persistence mode at boot.
        Optional<IntegrityStateStore.State> persisted = stateStore.load();
        if (persisted.isPresent()) {
            LOG.info(
                    "Integrity scheduler : persisted watermark detected (lastCheckedSeq="
                            + persisted.get().lastCheckedSeq()
                            + ", lastCheckedAt="
                            + persisted.get().lastCheckedAt()
                            + ")");
        }
        LOG.info(
                "ChainIntegrityScheduler enabled, interval="
                        + delayMs
                        + "ms, full-check-on-startup="
                        + props.fullCheckOnStartup()
                        + ", fail-fast-on-divergence="
                        + props.failFastOnDivergence()
                        + ", stateStore="
                        + stateStore.getClass().getSimpleName());
    }

    @Override
    public void destroy() {
        if (exec != null) exec.shutdownNow();
    }

    /** Convenience for test setup : pre-load a watermark before the first tick. */
    public void primeStateForTest(IntegrityStateStore.State state) {
        stateStore.save(state);
        firstTickDone.set(true); // skip full-check-on-startup so incremental fires
    }

    @SuppressWarnings("unused")
    private static Instant nowFloor() {
        return Instant.now();
    }
}
