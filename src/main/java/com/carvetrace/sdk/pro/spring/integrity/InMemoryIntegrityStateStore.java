/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Default no-persistence {@link IntegrityStateStore}. The watermark is kept in process memory and
 * lost on restart — restarts re-walk the full chain. Applications that want crash-safe resume
 * supply a persistent implementation.
 */
public final class InMemoryIntegrityStateStore implements IntegrityStateStore {

    private final AtomicReference<State> state = new AtomicReference<>();

    @Override
    public Optional<State> load() {
        return Optional.ofNullable(state.get());
    }

    @Override
    public void save(State newState) {
        state.set(newState);
    }

    @Override
    public void clear() {
        state.set(null);
    }
}
