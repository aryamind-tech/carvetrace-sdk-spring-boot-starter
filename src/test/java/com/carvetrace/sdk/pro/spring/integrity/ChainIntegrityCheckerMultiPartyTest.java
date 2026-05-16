/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.integrity;

import static org.assertj.core.api.Assertions.assertThat;

import com.carvetrace.protocol.chain.HashComputer;
import com.carvetrace.protocol.crypto.KeyFingerprint;
import com.carvetrace.protocol.event.CarveEvent;
import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.event.MultiPartyMode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * v0.2.6 — CARVETRACE.MULTIPARTY.VERIFY.WIRE Phase 5 wiring : the {@link ChainIntegrityChecker}
 * re-verifies multi-party signatures on each event when an application-supplied key resolver is
 * present. Closes RECON_TAMPER_PROTECTIONS scenario 10.
 */
class ChainIntegrityCheckerMultiPartyTest {

    private static final byte[] SCHEMA = new byte[EventHash.LENGTH];

    private record Signer(PublicKey pub, PrivateKey priv, byte[] fp) {}

    private static Signer newSigner() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair kp = kpg.generateKeyPair();
            return new Signer(
                    kp.getPublic(), kp.getPrivate(), KeyFingerprint.fingerprint(kp.getPublic()));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] sign(PrivateKey priv, byte[] preimage) {
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(priv);
            s.update(preimage);
            return s.sign();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Function<byte[], PublicKey> registry(Signer... signers) {
        Map<String, PublicKey> m = new HashMap<>();
        for (Signer s : signers) m.put(HexFormat.of().formatHex(s.fp), s.pub);
        return fp -> m.get(HexFormat.of().formatHex(fp));
    }

    private static CarveEvent multiPartyEvent(Signer primary, Signer co1, Signer co2) {
        byte[] payload = "multi".getBytes();
        List<byte[]> additional = List.of(co1.fp, co2.fp);
        byte[] preimage =
                HashComputer.preimageMultiParty(
                        EventHash.GENESIS,
                        1L,
                        SCHEMA,
                        primary.fp,
                        MultiPartyMode.REQUIRED_ALL,
                        additional,
                        0,
                        payload,
                        List.of());
        byte[] sigP = sign(primary.priv, preimage);
        byte[] sigC1 = sign(co1.priv, preimage);
        byte[] sigC2 = sign(co2.priv, preimage);
        EventHash h =
                HashComputer.computeHashMultiParty(
                        EventHash.GENESIS,
                        1L,
                        SCHEMA,
                        primary.fp,
                        MultiPartyMode.REQUIRED_ALL,
                        additional,
                        0,
                        payload,
                        List.of());
        return new CarveEvent(
                h,
                EventHash.GENESIS,
                1L,
                SCHEMA,
                primary.fp,
                payload,
                sigP,
                List.of(),
                MultiPartyMode.REQUIRED_ALL,
                additional,
                List.of(sigP, sigC1, sigC2),
                0);
    }

    private static final ApplicationEventPublisher NO_OP =
            new ApplicationEventPublisher() {
                @Override
                public void publishEvent(ApplicationEvent event) {}

                @Override
                public void publishEvent(Object event) {}
            };

    @Test
    void valid_multiparty_event_passes_and_increments_valid_counter() {
        Signer p = newSigner();
        Signer c1 = newSigner();
        Signer c2 = newSigner();
        CarveEvent mp = multiPartyEvent(p, c1, c2);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(
                        () -> List.of(mp).iterator(), mr, NO_OP, registry(p, c1, c2));
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.multiPartyEventsChecked()).isEqualTo(1L);
        assertThat(r.multiPartyAllValid()).isTrue();
        assertThat(mr.find("carvetrace_chain_multiparty_check_total")
                        .tag("outcome", "valid")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void stripped_cosigner_signature_surfaces_as_FAIL() {
        Signer p = newSigner();
        Signer c1 = newSigner();
        Signer c2 = newSigner();
        CarveEvent mp = multiPartyEvent(p, c1, c2);
        // Replace the c2 signature with junk to simulate a strip-and-pad attack.
        byte[] junk = new byte[mp.signatures().get(2).length];
        CarveEvent tampered =
                new CarveEvent(
                        mp.hash(),
                        mp.parentHash(),
                        mp.hlc(),
                        mp.schemaHash(),
                        mp.producerKeyFingerprint(),
                        mp.payload(),
                        mp.producerSignature(),
                        mp.intendedAfter(),
                        mp.multiPartyMode(),
                        mp.additionalSigners(),
                        List.of(mp.signatures().get(0), mp.signatures().get(1), junk),
                        mp.thresholdRequired());
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(
                        () -> List.of(tampered).iterator(), mr, NO_OP, registry(p, c1, c2));
        IntegrityCheckResult r = checker.check();
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.FAIL);
        assertThat(r.multiPartyAllValid()).isFalse();
        assertThat(r.multiPartyFailureReason()).contains("multi-party signature failure");
        assertThat(mr.find("carvetrace_chain_multiparty_check_total")
                        .tag("outcome", "invalid")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }

    @Test
    void multiparty_check_skipped_when_no_resolver_supplied() {
        Signer p = newSigner();
        Signer c1 = newSigner();
        Signer c2 = newSigner();
        CarveEvent mp = multiPartyEvent(p, c1, c2);
        SimpleMeterRegistry mr = new SimpleMeterRegistry();
        ChainIntegrityChecker checker =
                new ChainIntegrityChecker(() -> List.of(mp).iterator(), mr, NO_OP);
        IntegrityCheckResult r = checker.check();
        // Cascade check still passes ; multi-party stats are absent.
        assertThat(r.outcome()).isEqualTo(IntegrityCheckResult.Status.PASS);
        assertThat(r.multiPartyEventsChecked()).isEqualTo(0L);
        assertThat(r.multiPartyAllValid()).isTrue();
    }
}
