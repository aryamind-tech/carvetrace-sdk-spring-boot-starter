/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 *
 * This file is part of Carvetrace commercial software.
 * Use is governed by the proprietary license at the repository root
 * (see LICENSE.md). Commercial license terms apply.
 */
package com.carvetrace.sdk.pro.spring;

import com.carvetrace.protocol.crypto.KeyFingerprint;
import com.carvetrace.sdk.EventSigner;
import com.carvetrace.sdk.persistence.ChainHead;
import com.carvetrace.sdk.persistence.ChainHeadStore;
import com.carvetrace.sdk.persistence.ConsumerCheckpointer;
import com.carvetrace.sdk.pro.runtime.CarveRuntime;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * In-memory {@link CarveRuntime} helpers for the starter's structural tests.
 *
 * <p>The full byte-identity proof between the annotation runtime and the direct API ships in
 * {@code carvetrace-sdk-java-pro}'s {@code AnnotationVsDirectApiByteIdentityTest}; these helpers
 * just produce a buildable runtime so the auto-config wiring tests can exercise bean
 * conditions without touching disk or RocksDB.
 */
public final class TestRuntimes {

    private TestRuntimes() {}

    public static CarveRuntime minimal() {
        return minimalWithSink(event -> {});
    }

    /**
     * Same as {@link #minimal()} but accepts a custom {@link com.carvetrace.sdk.pro.runtime.EventSink}
     * so the lifecycle integration tests (F-14 closure, prompt 09.07.1) can plug in a
     * {@code LifecycleEventCapture} in place of the no-op sink.
     */
    public static CarveRuntime minimalWithSink(com.carvetrace.sdk.pro.runtime.EventSink sink) {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair kp = g.generateKeyPair();
            byte[] fp = KeyFingerprint.fingerprint(kp.getPublic());
            return CarveRuntime.builder()
                    .chainHeadStore(new InMemoryChainHeadStore())
                    .consumerCheckpointer(new InMemoryConsumerCheckpointer())
                    .signer(new EventSigner(kp.getPrivate()))
                    .producerKeyFingerprint(fp)
                    .sink(sink)
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException("test runtime build failed", e);
        }
    }

    /** Trivial in-memory ChainHeadStore for tests. */
    static final class InMemoryChainHeadStore implements ChainHeadStore {
        private final Map<String, ChainHead> heads = new HashMap<>();

        @Override
        public synchronized Optional<ChainHead> getHead(String producerId, int shardId) {
            return Optional.ofNullable(heads.get(producerId + "/" + shardId));
        }

        @Override
        public synchronized boolean compareAndSwap(
                String producerId, int shardId, ChainHead expected, ChainHead next) {
            String k = producerId + "/" + shardId;
            ChainHead current = heads.getOrDefault(k, ChainHead.GENESIS);
            if (!current.equals(expected)) {
                return false;
            }
            heads.put(k, next);
            return true;
        }
    }

    /** Trivial in-memory ConsumerCheckpointer for tests. */
    static final class InMemoryConsumerCheckpointer implements ConsumerCheckpointer {
        private final Map<String, ChainHead> ckpt = new HashMap<>();

        @Override
        public synchronized Optional<ChainHead> getCheckpoint(String consumerId, String producerId) {
            return Optional.ofNullable(ckpt.get(consumerId + "@" + producerId));
        }

        @Override
        public synchronized void recordCheckpoint(
                String consumerId, String producerId, ChainHead position) {
            ckpt.put(consumerId + "@" + producerId, position);
        }
    }
}
