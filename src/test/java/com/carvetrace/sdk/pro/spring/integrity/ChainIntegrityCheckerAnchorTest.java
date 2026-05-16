/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.carvetrace.protocol.chain.HashComputer;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.lifecycle.LifecycleSchemaHashes;
import com.carvetrace.protocol.lifecycle.proto.ExternalTimeAnchor;
import com.carvetrace.protocol.lifecycle.proto.LifecycleEvent;
import com.carvetrace.verify.anchor.AnchorVerificationResult;
import com.carvetrace.verify.anchor.Rfc3161AnchorVerifier;
import com.google.protobuf.ByteString;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

class ChainIntegrityCheckerAnchorTest {

    private static final byte[] FP = new byte[HashComputer.PRODUCER_KEY_FINGERPRINT_LENGTH];
    private static final byte[] EMPTY_SIG = new byte[0];
    private static final byte[] PLAIN_SCHEMA = new byte[EventHash.LENGTH];

    private static final ApplicationEventPublisher NO_OP =
            new ApplicationEventPublisher() {
                @Override
                public void publishEvent(ApplicationEvent event) {}

                @Override
                public void publishEvent(Object event) {}
            };

    private static CarveEvent plainEvent(EventHash parent, long i) {
        byte[] payload = ("evt-" + i).getBytes();
        EventHash hash =
                HashComputer.computeHash(parent, i, PLAIN_SCHEMA, FP, payload, List.of());
        return new CarveEvent(
                hash, parent, i, PLAIN_SCHEMA, FP, payload, EMPTY_SIG, List.of());
    }

    private static CarveEvent anchorEvent(EventHash parent, long i, ExternalTimeAnchor anchor) {
        byte[] schema = LifecycleSchemaHashes.EXTERNAL_TIME_ANCHOR;
        byte[] payload = LifecycleEvent.newBuilder().setExternalTimeAnchor(anchor).build().toByteArray();
        EventHash hash =
                HashComputer.computeHash(parent, i, schema, FP, payload, List.of());
        return new CarveEvent(hash, parent, i, schema, FP, payload, EMPTY_SIG, List.of());
    }

    @Test
    void valid_anchor_event_passes_and_increments_valid_counter() {
        EventHash parent = EventHash.GENESIS;
        CarveEvent e0 = plainEvent(parent, 0);
        ExternalTimeAnchor anchor =
                ExternalTimeAnchor.newBuilder()
                        .setAnchoredChainHash(ByteString.copyFrom(e0.hash().toByteArray()))
                        .setRfc3161Token(ByteString.copyFromUtf8("stub-token"))
                        .setTsaIdentity("test-tsa")
                        .setAnchoredHlc(123L)
                        .build();
        CarveEvent e1 = anchorEvent(e0.hash(), 1, anchor);
        List<CarveEvent> chain = new ArrayList<>(List.of(e0, e1));

        Rfc3161AnchorVerifier verifier = mock(Rfc3161AnchorVerifier.class);
        when(verifier.verify((ExternalTimeAnchor) org.mockito.ArgumentMatchers.any()))
                .thenReturn(AnchorVerificationResult.verified("test-tsa", java.time.Instant.now()));

        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(chain::iterator, mr, NO_OP, null, verifier);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(mr.find("carvetrace_chain_anchors_total")
                        .tag("outcome", "valid")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void anchored_chain_hash_mismatch_fails_with_clear_reason() {
        EventHash parent = EventHash.GENESIS;
        CarveEvent e0 = plainEvent(parent, 0);
        // Anchor declares the WRONG predecessor hash.
        byte[] wrongHash = new byte[32];
        for (int i = 0; i < 32; i++) wrongHash[i] = (byte) 0xff;
        ExternalTimeAnchor anchor =
                ExternalTimeAnchor.newBuilder()
                        .setAnchoredChainHash(ByteString.copyFrom(wrongHash))
                        .setRfc3161Token(ByteString.copyFromUtf8("stub"))
                        .setTsaIdentity("test-tsa")
                        .setAnchoredHlc(123L)
                        .build();
        CarveEvent e1 = anchorEvent(e0.hash(), 1, anchor);
        Rfc3161AnchorVerifier verifier = mock(Rfc3161AnchorVerifier.class);

        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(
                        () -> List.of(e0, e1).iterator(), mr, NO_OP, null, verifier);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.FAIL);
        assertThat(r.divergenceReason()).contains("anchored_chain_hash does not match parent_hash");
        assertThat(mr.find("carvetrace_chain_anchors_total")
                        .tag("outcome", "invalid")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void rfc3161_token_failure_surfaces_as_chain_fail() {
        EventHash parent = EventHash.GENESIS;
        CarveEvent e0 = plainEvent(parent, 0);
        ExternalTimeAnchor anchor =
                ExternalTimeAnchor.newBuilder()
                        .setAnchoredChainHash(ByteString.copyFrom(e0.hash().toByteArray()))
                        .setRfc3161Token(ByteString.copyFromUtf8("invalid"))
                        .setTsaIdentity("test-tsa")
                        .setAnchoredHlc(123L)
                        .build();
        CarveEvent e1 = anchorEvent(e0.hash(), 1, anchor);
        Rfc3161AnchorVerifier verifier = mock(Rfc3161AnchorVerifier.class);
        when(verifier.verify((ExternalTimeAnchor) org.mockito.ArgumentMatchers.any()))
                .thenReturn(
                        AnchorVerificationResult.failed(
                                AnchorVerificationResult.AttributionCode.EXTERNAL_TIME_ANCHOR_UNKNOWN_TSA,
                                "no matching root in trust store"));

        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(
                        () -> List.of(e0, e1).iterator(), mr, NO_OP, null, verifier);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.FAIL);
        assertThat(r.divergenceReason()).contains("EXTERNAL_TIME_ANCHOR_UNKNOWN_TSA");
        assertThat(mr.find("carvetrace_chain_anchors_total")
                        .tag("outcome", "invalid")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void no_anchor_verifier_means_anchor_events_ignored() {
        EventHash parent = EventHash.GENESIS;
        CarveEvent e0 = plainEvent(parent, 0);
        ExternalTimeAnchor anchor =
                ExternalTimeAnchor.newBuilder()
                        .setAnchoredChainHash(ByteString.copyFrom(e0.hash().toByteArray()))
                        .setRfc3161Token(ByteString.copyFromUtf8("stub"))
                        .build();
        CarveEvent e1 = anchorEvent(e0.hash(), 1, anchor);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(() -> List.of(e0, e1).iterator(), mr, NO_OP);
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        // Counters are registered eagerly but stay at zero — the v0.2.4 surface is preserved.
        assertThat(mr.find("carvetrace_chain_anchors_total")
                        .tag("outcome", "valid")
                        .counter()
                        .count())
                .isEqualTo(0.0);
        assertThat(mr.find("carvetrace_chain_anchors_total")
                        .tag("outcome", "invalid")
                        .counter()
                        .count())
                .isEqualTo(0.0);
    }
}
