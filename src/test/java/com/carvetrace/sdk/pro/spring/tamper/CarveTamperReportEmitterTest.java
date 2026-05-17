/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tamper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.carvetrace.protocol.event.EventHash;
import com.carvetrace.protocol.tamper.proto.TamperReport;
import com.carvetrace.protocol.tamper.proto.TamperType;
import com.carvetrace.sdk.pro.spring.integrity.ChainIntegrityDivergenceEvent;
import com.carvetrace.sdk.pro.spring.integrity.IntegrityCheckResult;
import com.carvetrace.verify.tamper.TamperReportVerifier;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CarveTamperReportEmitterTest {

    private static Path writePem(Path dir) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] pkcs8 = kp.getPrivate().getEncoded();
        String b64 = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pkcs8);
        String pem = "-----BEGIN PRIVATE KEY-----\n" + b64 + "\n-----END PRIVATE KEY-----\n";
        Path key = dir.resolve("op.pem");
        Files.writeString(key, pem);
        return key;
    }

    @Test
    void fail_event_emits_signed_tamp_file(@TempDir Path tmp) throws Exception {
        Path key = writePem(tmp);
        Path outDir = tmp.resolve("tamper-reports");
        CarveTamperReportProperties props =
                new CarveTamperReportProperties(
                        true,
                        outDir.toString(),
                        key.toString(),
                        "acme",
                        "Acme",
                        7,
                        "postgres-prod");
        CarveTamperReportEmitter.KeyMaterial km =
                CarveTamperReportEmitter.loadKeyMaterial(Path.of(props.signingKeyPath()));
        CarveTamperReportEmitter emitter =
                new CarveTamperReportEmitter(props, km.privateKey(), km.fingerprint(), Optional.empty());

        IntegrityCheckResult fail =
                IntegrityCheckResult.fail(
                        100, 42, "parent_hash mismatch at seq 42", Duration.ofMillis(500), Instant.now());
        emitter.onDivergence(new ChainIntegrityDivergenceEvent(this, fail));

        try (Stream<Path> stream = Files.list(outDir)) {
            Path emitted = stream.findFirst().orElseThrow();
            assertTrue(emitted.getFileName().toString().endsWith(".tamp"));
            TamperReport parsed = TamperReport.parseFrom(Files.readAllBytes(emitted));
            assertEquals(42L, parsed.getFirstDivergenceSeq());
            assertEquals(TamperType.TAMPER_CHAIN_LINK_BROKEN, parsed.getType());
            assertEquals("acme", parsed.getProducerId());
            assertEquals(7, parsed.getProducerShardId());
            // Reconstruct the public key from the same private key the emitter used.
            java.security.PublicKey pub = derivePub(key);
            TamperReportVerifier.Result res = TamperReportVerifier.verify(parsed, pub);
            assertTrue(res.ok(), () -> "emitted tamper file MUST verify: " + res);
        }
    }

    @Test
    void pass_event_emits_nothing(@TempDir Path tmp) throws Exception {
        Path key = writePem(tmp);
        Path outDir = tmp.resolve("tamper-reports");
        CarveTamperReportProperties props =
                new CarveTamperReportProperties(
                        true, outDir.toString(), key.toString(), "acme", "Acme", 0, "src");
        CarveTamperReportEmitter.KeyMaterial km =
                CarveTamperReportEmitter.loadKeyMaterial(Path.of(props.signingKeyPath()));
        CarveTamperReportEmitter emitter =
                new CarveTamperReportEmitter(props, km.privateKey(), km.fingerprint(), Optional.empty());

        IntegrityCheckResult pass =
                IntegrityCheckResult.pass(100, Duration.ofMillis(500), Instant.now());
        emitter.onDivergence(new ChainIntegrityDivergenceEvent(this, pass));

        try (Stream<Path> stream = Files.list(outDir)) {
            assertEquals(0, stream.count(), "PASS event MUST NOT produce a .tamp file");
        } catch (IOException probablyEmptyDir) {
            // Directory may not exist if pre-create failed gracefully — that's still "0 files".
        }
    }

    @Test
    void build_populates_full_window_text_when_no_anchors(@TempDir Path tmp) throws Exception {
        Path key = writePem(tmp);
        CarveTamperReportProperties props =
                new CarveTamperReportProperties(
                        true,
                        tmp.toString(),
                        key.toString(),
                        "p",
                        "",
                        0,
                        "");
        CarveTamperReportEmitter.KeyMaterial km =
                CarveTamperReportEmitter.loadKeyMaterial(Path.of(props.signingKeyPath()));
        CarveTamperReportEmitter emitter =
                new CarveTamperReportEmitter(props, km.privateKey(), km.fingerprint(), Optional.empty());

        TamperReport r =
                emitter.build(
                        IntegrityCheckResult.fail(
                                5, 1, "x", Duration.ofMillis(10), Instant.ofEpochMilli(1_700_000_000_000L)));
        assertEquals(
                "unknown (no TSA anchors configured)",
                r.getDetectionWindowUtc(),
                "no anchors → unknown window");
    }

    private static java.security.PublicKey derivePub(Path pemPath) throws Exception {
        // Mirror the emitter's derivation path so the test verifies what the bean produces.
        String pem = Files.readString(pemPath);
        String b64 =
                pem.replace("-----BEGIN PRIVATE KEY-----", "")
                        .replace("-----END PRIVATE KEY-----", "")
                        .replaceAll("\\s", "");
        byte[] pkcs8 = Base64.getDecoder().decode(b64);
        java.security.KeyFactory kf = java.security.KeyFactory.getInstance("EC");
        java.security.PrivateKey priv =
                kf.generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(pkcs8));
        return CarveTamperReportEmitter.PemPublicKeyDeriver.deriveFromPrivate(priv);
    }

    /** Suppress unused-import warning for MessageDigest / EventHash. */
    @SuppressWarnings("unused")
    private static void touch() throws Exception {
        MessageDigest.getInstance("SHA-256");
        EventHash.fromHex("00".repeat(32));
    }
}
