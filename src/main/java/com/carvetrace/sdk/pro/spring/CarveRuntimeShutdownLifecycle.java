/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 *
 * Unauthorized copying, distribution, modification, or use of this
 * file, via any medium, is strictly prohibited.
 */
package com.carvetrace.sdk.pro.spring;

import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import java.util.Objects;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;

/**
 * Spring lifecycle participation for {@link CarveRuntime#shutdown()} (D47.4c, F-16 closure,
 * prompt 09.07.1.1 Phase 4). Wired from {@link CarveAutoConfiguration} as a singleton bean.
 *
 * <p>The shutdown happens via TWO complementary mechanisms:
 *
 * <ul>
 *   <li>{@link SmartLifecycle#stop()} fires during context close — the primary path for
 *       {@code @SpringBootTest}-driven test cleanup AND for production
 *       {@code SpringApplication#run}-managed apps that exit via {@code SIGTERM}.
 *   <li>{@link DisposableBean#destroy()} fires during bean factory destruction — covers
 *       application contexts that close via {@code ConfigurableApplicationContext.close()}
 *       without going through the SmartLifecycle stop phase first (rare in practice but
 *       possible for explicitly-managed contexts).
 * </ul>
 *
 * <p>Both mechanisms guard via {@link CarveRuntime#shutdown()}'s internal {@code AtomicBoolean} so
 * a double-fire (stop + destroy both invoked) is a no-op on the second call; the runtime emits
 * exactly one {@code producer.suspended} per registered producer-id regardless of which Spring
 * lifecycle hook drives it.
 *
 * <p>{@link SmartLifecycle#getPhase()} returns {@link Integer#MIN_VALUE} so this lifecycle stops
 * before any user-defined SmartLifecycle bean — the suspend events should land on the sink
 * BEFORE downstream sinks (Kafka producers, database connection pools, etc.) tear themselves
 * down.
 *
 * <p>{@code @PreDestroy} (the prompt's first-choice mechanism) was considered but
 * {@code jakarta.annotation-api} is not on the starter's compile classpath at v0.1.0 (it ships
 * only in test scope via {@code spring-boot-starter-test}). {@link DisposableBean#destroy()} is
 * the equivalent Spring-native hook with the same semantics and same firing point in the
 * destroy sequence — adopted here per the prompt's "fall back if needed" guidance to avoid
 * adding a new compile-scope dependency to the starter.
 */
public class CarveRuntimeShutdownLifecycle implements SmartLifecycle, DisposableBean {

    private final CarveRuntime runtime;
    private volatile boolean running = false;

    public CarveRuntimeShutdownLifecycle(CarveRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public void start() {
        running = true;
    }

    /**
     * Run shutdown synchronously and surface failures via {@link RuntimeException} — Spring's
     * {@link SmartLifecycle} contract logs and continues for shutdown hooks, which matches the
     * desired "best-effort emit; never block the rest of the shutdown sequence" semantics.
     */
    @Override
    public void stop() {
        running = false;
        try {
            runtime.shutdown();
        } catch (Exception e) {
            throw new RuntimeException(
                    "CarveRuntime.shutdown() failed during SmartLifecycle.stop()", e);
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        // Auto-start so isRunning() is true immediately after the context refresh — required
        // for SmartLifecycle.stop() to fire on context close.
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }

    /**
     * Belt-and-braces shutdown trigger via {@link DisposableBean}. Runs during bean factory
     * destruction; whichever of {@link #stop()} or {@link #destroy()} runs first wins — the
     * runtime's idempotency guard handles the second.
     */
    @Override
    public void destroy() throws Exception {
        runtime.shutdown();
    }
}
