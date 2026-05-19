/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import com.carvetrace.protocol.report.proto.TsaAnchor;
import com.google.protobuf.InvalidProtocolBufferException;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import org.rocksdb.Options;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;

/**
 * CARVETRACE.V04.TSA_CADENCE_REFACTOR — persistent {@link TsaAnchorStore} backed by a dedicated
 * RocksDB instance.
 *
 * <p><b>Why RocksDB and not in-memory</b> (operator decision Q4) : RFC 3161 tokens are PAID
 * (~€0.05–0.10 each via a QTSP) and CANNOT be re-fetched once lost — unlike OpenTimestamps
 * proofs which the public calendars can re-issue. An in-memory store would discard paid tokens
 * on every JVM restart ; a persistent store survives restarts and preserves the audit-trail
 * history for range queries months after operation.
 *
 * <p><b>Storage layout</b> :
 *
 * <ul>
 *   <li>One RocksDB instance per producer (typically colocated with the chain RocksDB but on a
 *       distinct path : the chain and the anchor store are independently maintainable)
 *   <li>Key pattern : {@code "tsa_anchor:" + zeroPadded20(covers_chain_seq_to)} — fixed-width
 *       zero-padded so RocksDB's lexicographic byte ordering = numeric ordering by seq
 *   <li>Value : the {@link TsaAnchor} proto's wire-format bytes
 * </ul>
 *
 * <p><b>Range queries</b> : {@link #anchorsForRange(long, long)} uses a {@link RocksIterator}
 * to seek to {@code zeroPadded20(fromSeq)} and walk forward, stopping when the parsed anchor's
 * {@code covers_chain_seq_from} exceeds {@code toSeq}. The "no false negatives" contract is
 * preserved : anchors whose range overlaps the requested range are always returned.
 *
 * <p><b>Concurrency</b> : a single producer JVM instance opens the store ; the store itself
 * is thread-safe via RocksDB's internal locking. Multiple writers across JVMs are NOT supported
 * (RocksDB single-process exclusive lock applies).
 *
 * <p><b>Lifecycle</b> : implements {@link Closeable} ; the auto-configuration closes the store
 * on Spring context shutdown.
 */
public class RocksDbTsaAnchorStore implements TsaAnchorStore, Closeable {

    private static final Logger LOG = Logger.getLogger(RocksDbTsaAnchorStore.class.getName());
    private static final String KEY_PREFIX = "tsa_anchor:";
    private static final int SEQ_KEY_WIDTH = 20; // long max digits

    /** Loaded once per JVM. RocksDB JNI requires this before any DB open. */
    private static volatile boolean LIBRARY_LOADED = false;

    private final RocksDB db;
    private final Options options;
    private final Path dataPath;

    /**
     * Open (or create) a RocksDB-backed anchor store at the given filesystem path. The path is
     * expected to be operator-controlled and persistent across restarts ; typical deployment
     * sits the store alongside the chain RocksDB under {@code {data-dir}/tsa-anchors/}.
     */
    public static RocksDbTsaAnchorStore open(Path dataPath) throws IOException {
        loadLibrary();
        Files.createDirectories(dataPath);
        Options opts = new Options().setCreateIfMissing(true);
        try {
            RocksDB db = RocksDB.open(opts, dataPath.toAbsolutePath().toString());
            LOG.info("RocksDbTsaAnchorStore opened at " + dataPath);
            return new RocksDbTsaAnchorStore(db, opts, dataPath);
        } catch (RocksDBException e) {
            opts.close();
            throw new IOException(
                    "failed to open RocksDB anchor store at " + dataPath + " : " + e.getMessage(),
                    e);
        }
    }

    private RocksDbTsaAnchorStore(RocksDB db, Options options, Path dataPath) {
        this.db = db;
        this.options = options;
        this.dataPath = dataPath;
    }

    @Override
    public void persistFreshAnchor(TsaAnchor anchor) {
        byte[] key = keyFor(anchor.getCoversChainSeqTo());
        byte[] value = anchor.toByteArray();
        try {
            db.put(key, value);
        } catch (RocksDBException e) {
            // Per operator Q2 : fail-silent but observable. The scheduler caller already
            // emits the structured WARN ; here we just rethrow as unchecked so the caller can
            // count the failure correctly. The RocksDB write is local + fast ; failure here
            // is rare and typically indicates disk full / corruption.
            throw new IllegalStateException(
                    "RocksDB put failed for anchor coversChainSeqTo="
                            + anchor.getCoversChainSeqTo(),
                    e);
        }
    }

    @Override
    public List<TsaAnchor> anchorsForRange(long fromSeq, long toSeq) {
        List<TsaAnchor> out = new ArrayList<>();
        try (RocksIterator it = db.newIterator()) {
            // Seek to the first anchor whose covers_chain_seq_to >= fromSeq. The key encodes
            // covers_chain_seq_to, so seeking to keyFor(fromSeq) lands at the first such
            // entry (RocksDB seek is "first key >= seekKey" in lexicographic order, which
            // equals numeric order thanks to our zero-padding scheme).
            byte[] seekKey = keyFor(fromSeq);
            it.seek(seekKey);
            while (it.isValid()) {
                byte[] keyBytes = it.key();
                if (!startsWithPrefix(keyBytes)) {
                    break; // walked off the prefix
                }
                TsaAnchor anchor;
                try {
                    anchor = TsaAnchor.parseFrom(it.value());
                } catch (InvalidProtocolBufferException e) {
                    LOG.warning(
                            "corrupt anchor entry at key "
                                    + new String(keyBytes, StandardCharsets.UTF_8)
                                    + " — skipping : "
                                    + e.getMessage());
                    it.next();
                    continue;
                }
                // Break when the current anchor's lower bound exceeds toSeq — all subsequent
                // entries are sorted by covers_chain_seq_to ascending AND scheduler-emitted
                // anchors are contiguous-or-strictly-increasing, so a from > toSeq here means
                // no further entry can overlap.
                if (anchor.getCoversChainSeqFrom() > toSeq) {
                    break;
                }
                // Include if the anchor's range overlaps [fromSeq, toSeq] inclusive.
                if (anchor.getCoversChainSeqTo() >= fromSeq) {
                    out.add(anchor);
                }
                it.next();
            }
        }
        return out;
    }

    @Override
    public TsaAnchor mostRecent() {
        try (RocksIterator it = db.newIterator()) {
            it.seekToLast();
            while (it.isValid()) {
                byte[] keyBytes = it.key();
                if (!startsWithPrefix(keyBytes)) {
                    it.prev();
                    continue;
                }
                try {
                    return TsaAnchor.parseFrom(it.value());
                } catch (InvalidProtocolBufferException e) {
                    LOG.warning("corrupt anchor at seekToLast — walking backwards");
                    it.prev();
                }
            }
        }
        return null;
    }

    @Override
    public long lastAnchoredChainSeq() {
        TsaAnchor latest = mostRecent();
        return latest == null ? -1L : latest.getCoversChainSeqTo();
    }

    @Override
    public void close() {
        try {
            db.close();
        } finally {
            options.close();
        }
        LOG.info("RocksDbTsaAnchorStore closed at " + dataPath);
    }

    /** Visible for tests. */
    Path dataPath() {
        return dataPath;
    }

    // ---- Internals ----

    private static byte[] keyFor(long coversChainSeqTo) {
        String padded = String.format("%0" + SEQ_KEY_WIDTH + "d", Math.max(0L, coversChainSeqTo));
        return (KEY_PREFIX + padded).getBytes(StandardCharsets.UTF_8);
    }

    private static boolean startsWithPrefix(byte[] key) {
        if (key.length < KEY_PREFIX.length()) return false;
        for (int i = 0; i < KEY_PREFIX.length(); i++) {
            if (key[i] != (byte) KEY_PREFIX.charAt(i)) return false;
        }
        return true;
    }

    private static long parseSeqFromKey(byte[] key) {
        String s = new String(key, StandardCharsets.UTF_8);
        return Long.parseLong(s.substring(KEY_PREFIX.length()));
    }

    private static synchronized void loadLibrary() {
        if (!LIBRARY_LOADED) {
            RocksDB.loadLibrary();
            LIBRARY_LOADED = true;
        }
    }
}
