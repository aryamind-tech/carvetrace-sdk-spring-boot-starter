/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.protocol.report.proto.TsaAnchor;
import java.util.Collections;
import java.util.List;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — persistence SPI for RFC 3161 TSA anchors produced by
 * the cadence-configurable scheduler.
 *
 * <p>Modelled on {@link com.carvetrace.sdk.pro.spring.tsa.ots.OtsUpgradeStore} but with a
 * critical operational difference : TSA tokens are <b>PAID</b> (~€0.05-0.10 each via a QTSP)
 * and CANNOT be re-fetched once lost — unlike OpenTimestamps proofs which the public calendars
 * can re-issue from the same digest. Therefore the recommended implementation is a
 * <b>persistent</b> store (RocksDB CF, S3, filesystem) rather than an in-memory cache : a
 * restart of the producer JVM must not throw away paid TSA tokens that aren't yet embedded in
 * a generated report.
 *
 * <p>Phase 4 of the work order ships {@code RocksDbTsaAnchorStore} as the default
 * implementation. {@link #NO_OP} is a safe-by-default sentinel : when no real store is wired,
 * the scheduler still runs but emits a one-time WARN log and does nothing useful.
 *
 * <p>The {@link #anchorsForRange(long, long)} method is the load-bearing query that the report
 * builder calls in Phase 5 : "give me every TSA anchor whose [from, to] overlaps the
 * report's chain_seq period". Implementations should index by {@code covers_chain_seq_to} for
 * an efficient range scan.
 */
public interface TsaAnchorStore {

    /**
     * Persist a freshly-created TSA anchor. Called by {@link TsaScheduler} after a successful
     * RFC 3161 round-trip. The anchor's {@code covers_chain_seq_from} and
     * {@code covers_chain_seq_to} MUST be populated by the caller before invocation.
     */
    void persistFreshAnchor(TsaAnchor anchor);

    /**
     * Return every anchor whose [{@code covers_chain_seq_from}, {@code covers_chain_seq_to}]
     * overlaps the requested range [{@code fromSeq}, {@code toSeq}], inclusive on both ends.
     *
     * <p>Implementations MAY return additional anchors with adjacent ranges if doing so is
     * cheaper than precise filtering ; the report builder filters again on its side. The
     * minimum contract is "no false negatives" : every anchor whose range truly overlaps
     * MUST be in the result.
     *
     * <p>Returned list is ordered by {@code anchor_time_hlc} ascending.
     */
    List<TsaAnchor> anchorsForRange(long fromSeq, long toSeq);

    /**
     * Return the most recently persisted anchor, or null if the store is empty. Used by
     * {@link TsaScheduler#ensureFreshAnchorForReport(long, long)} to decide whether a fresh
     * report-time anchor is needed.
     */
    TsaAnchor mostRecent();

    /**
     * Return the highest {@code covers_chain_seq_to} value across all persisted anchors, or
     * {@code -1L} if the store is empty. Used by the scheduler to compute
     * {@code covers_chain_seq_from} for the next anchor (continuity).
     */
    long lastAnchoredChainSeq();

    /**
     * Safe-by-default no-op sentinel. The auto-configuration falls back to this when no
     * concrete store bean is wired ; the scheduler logs a startup WARN and otherwise behaves
     * as a black hole (paid tokens would be lost in this mode — DO NOT use in production).
     */
    TsaAnchorStore NO_OP =
            new TsaAnchorStore() {
                @Override
                public void persistFreshAnchor(TsaAnchor anchor) {
                    // intentionally empty — NO_OP discards
                }

                @Override
                public List<TsaAnchor> anchorsForRange(long fromSeq, long toSeq) {
                    return Collections.emptyList();
                }

                @Override
                public TsaAnchor mostRecent() {
                    return null;
                }

                @Override
                public long lastAnchoredChainSeq() {
                    return -1L;
                }
            };
}
