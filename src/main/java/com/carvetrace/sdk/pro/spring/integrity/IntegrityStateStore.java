/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import com.carvetrace.protocol.event.EventHash;
import java.time.Instant;
import java.util.Optional;

/**
 * SPI for persisting the {@link ChainIntegrityScheduler}'s last-checked watermark across producer
 * restarts. The starter ships {@link InMemoryIntegrityStateStore} as the default ; applications
 * that want crash-safe resume supply a persistent implementation (typically RocksDB-backed,
 * leveraging the same data directory as {@code RocksDbChainHeadStore}).
 *
 * <p>v0.2.x — closes CARVETRACE.SERIES.DEFERRALS.COMPLETE deferral B. Pre-v0.2.x the watermark
 * was tracked in-memory only, so every restart re-walked the full chain.
 */
public interface IntegrityStateStore {

    /**
     * The persisted (or in-memory) watermark left after the last successful integrity check.
     *
     * @param lastCheckedSeq zero-based index of the last event verified ; {@code -1} if no
     *     check has ever succeeded.
     * @param lastCheckedHash hash of the event at {@code lastCheckedSeq} ; the scheduler passes
     *     this as the {@code expectedParent} for the next incremental check. Equal to
     *     {@link EventHash#GENESIS} when {@code lastCheckedSeq == -1}.
     * @param lastCheckedAt wall-clock time of the last successful check (operator diagnostic only).
     */
    record State(long lastCheckedSeq, EventHash lastCheckedHash, Instant lastCheckedAt) {}

    /** Load the persisted state ; empty if none has been written yet. */
    Optional<State> load();

    /** Persist the state. Implementations SHOULD be crash-safe (fsync, journal, etc.). */
    void save(State state);

    /** Drop the persisted state so the next scheduler tick runs a full check from genesis. */
    void clear();
}
