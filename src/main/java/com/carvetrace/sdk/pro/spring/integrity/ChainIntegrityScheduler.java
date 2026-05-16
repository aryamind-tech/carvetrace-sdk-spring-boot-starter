/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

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
 * Background runner that invokes {@link ChainIntegrityChecker#check()} at the configured fixed
 * delay. The first pass after boot is always a full check ; subsequent passes are full checks too
 * in the v0.2.4 wire (incremental verification across passes requires persisted
 * {@code lastCheckedSeq} + {@code lastCheckedHash}, which is in-memory only here per the work
 * order's "stored en mémoire pour cette version" note).
 *
 * <p>If {@code carvetrace.integrity.fail-fast-on-divergence=true} and a FAIL outcome surfaces, the
 * scheduler invokes {@link ConfigurableApplicationContext#close()} so the producer exits before
 * extending an already-corrupted chain. The exit code is whatever Spring Boot returns for a
 * programmatic context close (typically 0 — operators wanting non-zero should pair this with a
 * {@link ChainIntegrityDivergenceEvent} listener that calls {@code System.exit(1)}).
 */
public class ChainIntegrityScheduler implements InitializingBean, DisposableBean {

    private static final Logger LOG = Logger.getLogger(ChainIntegrityScheduler.class.getName());

    private final ChainIntegrityChecker checker;
    private final CarveIntegrityProperties props;
    private final ConfigurableApplicationContext applicationContext;
    private final AtomicReference<IntegrityCheckResult> lastResult = new AtomicReference<>();
    private ScheduledExecutorService exec;

    public ChainIntegrityScheduler(
            ChainIntegrityChecker checker,
            CarveIntegrityProperties props,
            ConfigurableApplicationContext applicationContext) {
        this.checker = checker;
        this.props = props;
        this.applicationContext = applicationContext;
    }

    public IntegrityCheckResult lastResult() {
        return lastResult.get();
    }

    /** Invoked manually by tests, or by REST `/api/v1/integrity/check`. */
    public IntegrityCheckResult runOnce() {
        IntegrityCheckResult r = checker.check();
        lastResult.set(r);
        if (props.failFastOnDivergence() && r.outcome() == IntegrityCheckResult.Status.FAIL) {
            LOG.severe(
                    "fail-fast-on-divergence=true : closing ApplicationContext after FAIL at seq="
                            + r.firstDivergenceSeq());
            applicationContext.close();
        }
        return r;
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
        LOG.info(
                "ChainIntegrityScheduler enabled, interval="
                        + delayMs
                        + "ms, full-check-on-startup="
                        + props.fullCheckOnStartup()
                        + ", fail-fast-on-divergence="
                        + props.failFastOnDivergence());
    }

    @Override
    public void destroy() {
        if (exec != null) exec.shutdownNow();
    }
}
