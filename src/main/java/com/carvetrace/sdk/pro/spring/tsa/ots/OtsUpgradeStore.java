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
     * chain head to the OTS calendars). The legacy v0.3 storage seam.
     *
     * <p>Default implementation is a no-op so existing operators who only wired the upgrade
     * path are not silently changed. To enable hourly initial anchoring under v0.3 semantics,
     * override and persist the new anchor wherever your deployment keeps anchor records
     * (chain event, file, S3, ...); the next {@link #pending()} call must surface this anchor
     * so the upgrade loop picks up its eventual Bitcoin confirmation.
     *
     * <p><b>v0.4 backward-compat contract</b> : the new 5-arg
     * {@link #persistFreshAnchor(byte[], byte[], String, long, long)} delegates to THIS method
     * by default. v0.3 SPI implementations that override only this 3-arg form CONTINUE to
     * receive calls from the v0.4 scheduler (the range info is dropped). v0.4 implementations
     * that want to record the range MUST override the 5-arg form directly. See
     * {@code docs/migration-v0.3-to-v0.4.md} for the migration guide.
     *
     * @deprecated as of v0.4 ; prefer
     *     {@link #persistFreshAnchor(byte[], byte[], String, long, long)} which carries the
     *     {@code covers_chain_seq} range (operator decision Q5 — unify the proto shape
     *     between OTS and RFC 3161 schedulers).
     */
    @Deprecated(since = "0.4.0")
    default void persistFreshAnchor(byte[] chainHead, byte[] otsProofBytes, String calendarUrl) {
        // Default no-op — opt-in. Legacy SPI impls override THIS method.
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
     * <p><b>Backward compatibility (pre-commit audit P5)</b> : the default implementation
     * delegates to the legacy 3-arg
     * {@link #persistFreshAnchor(byte[], byte[], String)} form, dropping the range info. v0.3
     * SPI implementations that only override the 3-arg method continue to receive calls
     * without modification. v0.4 implementations that want to record the range MUST override
     * this 5-arg form directly (and may choose to also override the 3-arg form, in which case
     * the 3-arg override becomes unreachable from the v0.4 scheduler).
     */
    default void persistFreshAnchor(
            byte[] chainHead,
            byte[] otsProofBytes,
            String calendarUrl,
            long coversChainSeqFrom,
            long coversChainSeqTo) {
        // Backward-compat delegation : legacy 3-arg form is the storage seam ; range info is
        // intentionally dropped here. Customers wanting range persistence MUST override this
        // 5-arg form directly.
        persistFreshAnchor(chainHead, otsProofBytes, calendarUrl);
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
