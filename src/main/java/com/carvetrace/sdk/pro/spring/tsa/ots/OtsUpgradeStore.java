/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa.ots;

import com.carvetrace.verify.tsa.ots.OtsService;
import java.util.Collections;
import java.util.List;

/**
 * SPI for the OTS upgrade scheduler. Production deployments wire an implementation that knows
 * how to enumerate pending OpenTimestamps anchors (typically embedded in CanonicalReport files
 * on disk / S3 / etc.) and persist the upgraded result back. The SDK is intentionally agnostic
 * to where reports live.
 *
 * <p>When no bean of this type is wired, the scheduler skips its run (no-op). This keeps the
 * starter useful even for deployments that prefer the manual {@code carvetrace tsa upgrade-ots}
 * CLI flow over a long-running scheduler.
 */
public interface OtsUpgradeStore {

    /**
     * Enumerate anchors that need an upgrade attempt this cycle. Implementations typically
     * filter to {@code tsa_provider} starting {@code "OpenTimestamps:"} with empty
     * {@code btc_block_hash}.
     */
    List<PendingAnchor> pending();

    /**
     * Persist the outcome of an upgrade attempt for the given anchor. The implementation is
     * responsible for writing the new proof bytes + Bitcoin metadata back to wherever the
     * canonical report lives.
     */
    void record(PendingAnchor anchor, OtsService.UpgradeOutcome outcome);

    /**
     * ANCHOR_SIMPLIFICATION — persist a freshly-minted OTS anchor (initial submission of a
     * chain head to the OTS calendars). The scheduler invokes this every cycle when a chain-head
     * supplier is wired AND the operator-supplied store overrides this default.
     *
     * <p>Default implementation is a no-op so existing operators who only wired the upgrade
     * path are not silently changed. To enable hourly initial anchoring, override and persist
     * the new anchor wherever your deployment keeps anchor records (chain event, file, S3, ...);
     * the next {@link #pending()} call must surface this anchor so the upgrade loop picks up
     * its eventual Bitcoin confirmation.
     *
     * @deprecated as of v0.4 ; the cadence refactor introduces
     *     {@link #persistFreshAnchor(byte[], byte[], String, long, long)} which carries the
     *     {@code covers_chain_seq} range (operator decision Q5 — unify the proto shape between
     *     OTS and RFC 3161 schedulers). This 3-arg form delegates to the new 5-arg form with
     *     {@code coversChainSeqFrom = coversChainSeqTo = -1L} (legacy convention).
     */
    @Deprecated(since = "0.4.0")
    default void persistFreshAnchor(byte[] chainHead, byte[] otsProofBytes, String calendarUrl) {
        persistFreshAnchor(chainHead, otsProofBytes, calendarUrl, -1L, -1L);
    }

    /**
     * CARVETRACE.V04.TSA_CADENCE_REFACTOR Phase 7 — extended persistence with the chain_seq
     * range the freshly-minted anchor covers. {@code coversChainSeqFrom} and
     * {@code coversChainSeqTo} should be populated from the producer's chain head store at
     * tick time ({@code RocksDbChainHeadStore.getHead().producerSeq()} or equivalent).
     *
     * <p>When the scheduler cannot resolve the chain_seq (no supplier wired), it passes
     * {@code -1L} for both bounds and the store is expected to treat them as "unknown" — the
     * read-side coverage utility ({@code TsaAnchorCoverage} in {@code carvetrace-verify})
     * applies the legacy 0/0 convention for fraction computation.
     *
     * <p>Default no-op so existing operators are not silently changed.
     */
    default void persistFreshAnchor(
            byte[] chainHead,
            byte[] otsProofBytes,
            String calendarUrl,
            long coversChainSeqFrom,
            long coversChainSeqTo) {
        // intentionally empty — opt-in
    }

    /** No-op default. */
    OtsUpgradeStore NO_OP =
            new OtsUpgradeStore() {
                @Override
                public List<PendingAnchor> pending() {
                    return Collections.emptyList();
                }

                @Override
                public void record(PendingAnchor anchor, OtsService.UpgradeOutcome outcome) {}
            };

    /** Carries everything the upgrade call needs plus a caller-supplied identifier. */
    record PendingAnchor(String id, byte[] proofBytes, byte[] originalDigest) {}
}
