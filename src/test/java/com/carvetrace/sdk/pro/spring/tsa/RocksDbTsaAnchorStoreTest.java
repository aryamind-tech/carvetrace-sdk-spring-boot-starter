/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.report.proto.TsaAnchor;
import com.google.protobuf.ByteString;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR Phase 4 — {@link RocksDbTsaAnchorStore} integration tests
 * against a real RocksDB instance on a {@link TempDir}.
 *
 * <p>Coverage : round-trip persist + retrieve, range query semantics, ordering by
 * {@code covers_chain_seq_to}, durability across {@link RocksDbTsaAnchorStore#close()} +
 * reopen, and the corner cases {@code lastAnchoredChainSeq} on empty vs populated stores.
 */
class RocksDbTsaAnchorStoreTest {

    @Test
    void persist_then_most_recent_returns_the_last_one_written(@TempDir Path tmp)
            throws Exception {
        try (RocksDbTsaAnchorStore store = RocksDbTsaAnchorStore.open(tmp)) {
            assertThat(store.mostRecent()).as("empty store").isNull();
            assertThat(store.lastAnchoredChainSeq()).isEqualTo(-1L);

            store.persistFreshAnchor(anchor(50L, "DigiCert"));
            store.persistFreshAnchor(anchor(100L, "Sectigo"));
            store.persistFreshAnchor(anchor(150L, "GlobalSign"));

            TsaAnchor latest = store.mostRecent();
            assertThat(latest).isNotNull();
            assertThat(latest.getCoversChainSeqTo()).isEqualTo(150L);
            assertThat(latest.getTsaProvider()).isEqualTo("GlobalSign");
            assertThat(store.lastAnchoredChainSeq()).isEqualTo(150L);
        }
    }

    @Test
    void anchorsForRange_returns_overlapping_anchors_ordered_by_seq(@TempDir Path tmp)
            throws Exception {
        try (RocksDbTsaAnchorStore store = RocksDbTsaAnchorStore.open(tmp)) {
            // Anchors covering : 0-49, 50-99, 100-149, 150-199, 200-249
            store.persistFreshAnchor(anchorRange(0L, 49L, "A"));
            store.persistFreshAnchor(anchorRange(50L, 99L, "B"));
            store.persistFreshAnchor(anchorRange(100L, 149L, "C"));
            store.persistFreshAnchor(anchorRange(150L, 199L, "D"));
            store.persistFreshAnchor(anchorRange(200L, 249L, "E"));

            // Query 75 .. 175 → should return B (50-99), C (100-149), D (150-199)
            List<TsaAnchor> result = store.anchorsForRange(75L, 175L);
            assertThat(result).hasSize(3);
            assertThat(result.stream().map(TsaAnchor::getTsaProvider).toList())
                    .containsExactly("B", "C", "D");
        }
    }

    @Test
    void anchorsForRange_empty_when_no_overlap(@TempDir Path tmp) throws Exception {
        try (RocksDbTsaAnchorStore store = RocksDbTsaAnchorStore.open(tmp)) {
            store.persistFreshAnchor(anchorRange(0L, 49L, "A"));
            store.persistFreshAnchor(anchorRange(50L, 99L, "B"));

            assertThat(store.anchorsForRange(1000L, 2000L))
                    .as("query above the highest anchor seq → empty")
                    .isEmpty();
        }
    }

    @Test
    void anchorsForRange_inclusive_on_both_bounds(@TempDir Path tmp) throws Exception {
        try (RocksDbTsaAnchorStore store = RocksDbTsaAnchorStore.open(tmp)) {
            store.persistFreshAnchor(anchorRange(100L, 100L, "single"));

            assertThat(store.anchorsForRange(100L, 100L))
                    .as("point query on exact match")
                    .hasSize(1);
            assertThat(store.anchorsForRange(99L, 100L)).hasSize(1);
            assertThat(store.anchorsForRange(100L, 101L)).hasSize(1);
            assertThat(store.anchorsForRange(99L, 99L)).isEmpty();
            assertThat(store.anchorsForRange(101L, 200L)).isEmpty();
        }
    }

    @Test
    void durability_across_close_and_reopen(@TempDir Path tmp) throws Exception {
        // Mimic a JVM restart : write some anchors, close the store, reopen, assert the
        // anchors are still there. This is THE load-bearing test for the Q4 decision
        // (RocksDB CF vs in-memory) — if it fails, paid tokens would be lost on restart.
        try (RocksDbTsaAnchorStore store = RocksDbTsaAnchorStore.open(tmp)) {
            store.persistFreshAnchor(anchorRange(0L, 99L, "DigiCert"));
            store.persistFreshAnchor(anchorRange(100L, 199L, "Sectigo"));
        }
        // Reopen on the same path.
        try (RocksDbTsaAnchorStore reopened = RocksDbTsaAnchorStore.open(tmp)) {
            assertThat(reopened.lastAnchoredChainSeq())
                    .as("paid token coverage MUST survive JVM restart")
                    .isEqualTo(199L);
            List<TsaAnchor> all = reopened.anchorsForRange(0L, 500L);
            assertThat(all).hasSize(2);
            assertThat(all.get(0).getTsaProvider()).isEqualTo("DigiCert");
            assertThat(all.get(1).getTsaProvider()).isEqualTo("Sectigo");
        }
    }

    @Test
    void key_ordering_is_numeric_via_zero_padding(@TempDir Path tmp) throws Exception {
        // Write anchors out of numeric order with very different seq magnitudes ;
        // RocksDB lexicographic iteration MUST surface them in numeric order thanks to
        // the 20-digit zero-padding key format.
        try (RocksDbTsaAnchorStore store = RocksDbTsaAnchorStore.open(tmp)) {
            store.persistFreshAnchor(anchorRange(0L, 1_000_000L, "Big"));
            store.persistFreshAnchor(anchorRange(0L, 9L, "Tiny"));
            store.persistFreshAnchor(anchorRange(0L, 999L, "Medium"));

            List<TsaAnchor> all = store.anchorsForRange(0L, Long.MAX_VALUE);
            // RocksDB orders by key bytes ; zero-padding makes that = numeric order.
            assertThat(all.stream().map(TsaAnchor::getTsaProvider).toList())
                    .containsExactly("Tiny", "Medium", "Big");
        }
    }

    // ---- helpers ----

    private static TsaAnchor anchor(long coversTo, String provider) {
        return anchorRange(Math.max(0L, coversTo - 49L), coversTo, provider);
    }

    private static TsaAnchor anchorRange(long fromSeq, long toSeq, String provider) {
        return TsaAnchor.newBuilder()
                .setAnchorTimeHlc(System.currentTimeMillis())
                .setChainHeadAtAnchor(ByteString.copyFrom(new byte[32]))
                .setTsaTokenDer(ByteString.copyFrom(new byte[32]))
                .setTsaProvider(provider)
                .setCoversChainSeqFrom(fromSeq)
                .setCoversChainSeqTo(toSeq)
                .build();
    }
}
