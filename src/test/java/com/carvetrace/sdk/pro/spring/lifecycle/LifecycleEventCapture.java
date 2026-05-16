/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring.lifecycle;

import com.carvetrace.protocol.event.CarveEvent;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Test-only sink that captures every {@link CarveEvent} produced by an
 * {@link com.carvetrace.sdk.pro.runtime.CarveRuntime} so integration tests for
 * lifecycle event emission (D47.2 — {@code consumer.error},
 * {@code producer.registered}) can introspect the chain output without
 * depending on a real downstream Store node.
 *
 * <p>Wired in F-14 closure (prompt 09.07.1). Kept under
 * {@code src/test/java} so it never reaches the production artifact.
 *
 * <p>The capture is thread-safe — events arrive from whichever thread
 * the {@link com.carvetrace.sdk.pro.runtime.EventSink} is invoked on (producer
 * threads, dispatcher threads).
 */
public final class LifecycleEventCapture {

    private final List<CarveEvent> capturedEvents = new CopyOnWriteArrayList<>();

    /** Capture a single emitted event. Suitable for use as an {@code EventSink}. */
    public void capture(CarveEvent event) {
        capturedEvents.add(event);
    }

    /** Snapshot of all captured events, in arrival order. */
    public List<CarveEvent> events() {
        return List.copyOf(capturedEvents);
    }

    /**
     * Subset of captured events whose schema-hash equals {@code schemaHash}. Used by the
     * lifecycle integration tests to filter by event-kind (e.g. only
     * {@code producer.registered} or only {@code consumer.error}).
     */
    public List<CarveEvent> eventsBySchemaHash(byte[] schemaHash) {
        return capturedEvents.stream()
                .filter(e -> Arrays.equals(e.schemaHash(), schemaHash))
                .toList();
    }

    /** Drop every captured event. Tests call this in {@code @BeforeEach} for isolation. */
    public void clear() {
        capturedEvents.clear();
    }

    /** Total number of events captured so far (cheap alternative to {@code events().size()}). */
    public int size() {
        return capturedEvents.size();
    }
}
