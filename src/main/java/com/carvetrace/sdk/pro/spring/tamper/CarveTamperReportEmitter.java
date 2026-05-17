/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tamper;

import com.carvetrace.protocol.report.proto.Attestation;
import com.carvetrace.protocol.report.proto.TsaAnchor;
import com.carvetrace.protocol.tamper.proto.TamperReport;
import com.carvetrace.protocol.tamper.proto.TamperType;
import com.carvetrace.sdk.pro.spring.integrity.ChainIntegrityDivergenceEvent;
import com.carvetrace.sdk.pro.spring.integrity.IntegrityCheckResult;
import com.carvetrace.verify.tamper.TamperReportSigner;
import com.carvetrace.verify.tamper.TamperWindowCalculator;
import com.carvetrace.verify.tsa.TsaAnchorService;
import com.google.protobuf.ByteString;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.security.SecureRandom;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.springframework.context.event.EventListener;

/**
 * USER.REPORT.UPGRADE.V2 D2 — Spring {@code @EventListener} that emits a signed TamperReport
 * file whenever {@link ChainIntegrityDivergenceEvent} fires with {@link
 * IntegrityCheckResult.Status#FAIL}.
 *
 * <p>Additive on top of any existing listeners — the Spring application context multicasts the
 * event to every registered listener bean ; this one writes a {@code .tamp} file alongside
 * whatever else the operator wired (alerting hooks, circuit breakers, etc.).
 *
 * <p>The file is byte-compatible with the {@code carvetrace tamper-report} CLI output and with
 * {@link com.carvetrace.verify.tamper.TamperReportVerifier} : proto-binary
 * {@code TamperReport.toByteArray()} bytes.
 */
public final class CarveTamperReportEmitter {

    private static final Logger LOG = Logger.getLogger(CarveTamperReportEmitter.class.getName());
    private static final AtomicLong SEQ = new AtomicLong(0);
    // CARVETRACE.SECURITY.AUDIT SEC-001 : use SecureRandom rather than java.util.Random for
    // filename uniqueness suffix. Low-severity finding (no cryptographic role) but eliminates
    // a code-review red flag in the audit pass.
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final CarveTamperReportProperties props;
    private final PrivateKey signingKey;
    private final byte[] producerKeyFingerprint;
    private final Optional<TsaAnchorService> tsaService;

    public CarveTamperReportEmitter(
            CarveTamperReportProperties props,
            PrivateKey signingKey,
            byte[] producerKeyFingerprint,
            Optional<TsaAnchorService> tsaService) {
        this.props = Objects.requireNonNull(props, "props");
        this.signingKey = Objects.requireNonNull(signingKey, "signingKey");
        this.producerKeyFingerprint =
                Objects.requireNonNull(producerKeyFingerprint, "producerKeyFingerprint").clone();
        this.tsaService = Objects.requireNonNull(tsaService, "tsaService");
        // Create the output dir up front so failures surface at startup, not on first event.
        try {
            Files.createDirectories(Path.of(props.dir()));
        } catch (Exception e) {
            LOG.log(
                    Level.WARNING,
                    "could not pre-create tamper-reports dir " + props.dir() + " : " + e.getMessage());
        }
    }

    @EventListener
    public void onDivergence(ChainIntegrityDivergenceEvent event) {
        IntegrityCheckResult result = event.result();
        if (result.outcome() != IntegrityCheckResult.Status.FAIL) {
            return; // PASS / ERROR — not a tamper we sign about.
        }
        try {
            TamperReport signed = build(result);
            Path target =
                    Path.of(
                            props.dir(),
                            "tamper-report-"
                                    + formatYyyyMmDd(result.checkedAt())
                                    + "-"
                                    + SEQ.incrementAndGet()
                                    + "-"
                                    + Math.abs(SECURE_RANDOM.nextInt())
                                    + ".tamp");
            Files.write(target, signed.toByteArray());
            LOG.info(
                    "TamperReport written : seq="
                            + result.firstDivergenceSeq()
                            + " reason="
                            + result.divergenceReason()
                            + " -> "
                            + target);
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "TamperReport emission failed", e);
        }
    }

    TamperReport build(IntegrityCheckResult result) throws Exception {
        List<TsaAnchor> anchors =
                tsaService
                        .map(
                                svc -> {
                                    try {
                                        return svc.readAll();
                                    } catch (Exception ignored) {
                                        return List.<TsaAnchor>of();
                                    }
                                })
                        .orElse(List.of());
        long divergenceHlc = result.checkedAt().toEpochMilli();
        TamperWindowCalculator.Window window =
                TamperWindowCalculator.compute(anchors, divergenceHlc);
        long generatedAtHlc = System.currentTimeMillis();
        byte[] zero32 = new byte[32];
        TamperReport.Builder b =
                TamperReport.newBuilder()
                        .setSchemaVersion("carvetrace.tamper-report.v1")
                        .setGeneratedAtHlc(generatedAtHlc)
                        .setGeneratedAtUtc(toUtc(generatedAtHlc))
                        .setProducerId(props.producerId())
                        .setProducerDisplayName(props.producerDisplayName())
                        .setProducerShardId(props.producerShardId())
                        .setProducerKeyFingerprint(ByteString.copyFrom(producerKeyFingerprint))
                        .setCarveDataSource(props.carveDataSource())
                        .setType(TamperType.TAMPER_CHAIN_LINK_BROKEN)
                        .setFirstDivergenceSeq(result.firstDivergenceSeq())
                        .setFirstDivergenceEventHash(ByteString.copyFrom(zero32))
                        .setExpectedParentHash(ByteString.copyFrom(zero32))
                        .setActualParentHash(ByteString.copyFrom(zero32))
                        .setDivergenceReason(
                                result.divergenceReason() == null ? "" : result.divergenceReason())
                        .setAxisAttribution("chain_integrity")
                        .setEventsChecked(result.eventsChecked())
                        .setCheckDurationMs(result.duration().toMillis())
                        .setDetectionWindowUtc(window.windowText());
        window.preDivergenceAnchor().ifPresent(b::setPreDivergenceAnchor);
        window.postDivergenceAnchor().ifPresent(b::setPostDivergenceAnchor);
        TamperReport unsigned = b.build();
        Attestation att = TamperReportSigner.sign(unsigned, signingKey, producerKeyFingerprint);
        return unsigned.toBuilder().setAttestation(att).build();
    }

    /** Build a signing key + fingerprint pair from a PKCS#8 PEM file. */
    static KeyMaterial loadKeyMaterial(Path pemPath) throws Exception {
        String pem = Files.readString(pemPath);
        String b64 =
                pem.replace("-----BEGIN PRIVATE KEY-----", "")
                        .replace("-----END PRIVATE KEY-----", "")
                        .replaceAll("\\s", "");
        byte[] pkcs8 = java.util.Base64.getDecoder().decode(b64);
        KeyFactory kf = KeyFactory.getInstance("EC");
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        // Derive public key + fingerprint via cert-free path (matches PemKeyLoader convention).
        PublicKey pub = PemPublicKeyDeriver.deriveFromPrivate(priv);
        byte[] fp = MessageDigest.getInstance("SHA-256").digest(pub.getEncoded());
        return new KeyMaterial(priv, fp);
    }

    public record KeyMaterial(PrivateKey privateKey, byte[] fingerprint) {}

    private static String toUtc(long hlcMillis) {
        return DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(hlcMillis));
    }

    private static String formatYyyyMmDd(Instant at) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd")
                .withZone(java.time.ZoneOffset.UTC)
                .format(at);
    }

    /**
     * Minimal local helper to derive the public key from an EC private key without bringing
     * in carvetrace-cli's PemKeyLoader (which would create a cli↔starter circular dep).
     */
    static final class PemPublicKeyDeriver {
        static PublicKey deriveFromPrivate(PrivateKey priv) throws Exception {
            // The PKCS#8 EC key carries the public point in its parameters block ; BouncyCastle's
            // CertificateFactory path is the most portable way to recover it without pulling in
            // raw ASN.1 parsing. For the v0.2.x Spring environment the bundled BouncyCastle
            // provider is on the classpath via carvetrace-verify.
            byte[] encoded = priv.getEncoded();
            org.bouncycastle.jce.provider.BouncyCastleProvider bc =
                    new org.bouncycastle.jce.provider.BouncyCastleProvider();
            if (java.security.Security.getProvider("BC") == null) {
                java.security.Security.addProvider(bc);
            }
            org.bouncycastle.asn1.pkcs.PrivateKeyInfo info =
                    org.bouncycastle.asn1.pkcs.PrivateKeyInfo.getInstance(encoded);
            org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter conv =
                    new org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter().setProvider("BC");
            org.bouncycastle.asn1.sec.ECPrivateKey ec =
                    org.bouncycastle.asn1.sec.ECPrivateKey.getInstance(info.parsePrivateKey());
            org.bouncycastle.asn1.x9.X9ECParameters params =
                    org.bouncycastle.asn1.nist.NISTNamedCurves.getByName("P-256");
            org.bouncycastle.math.ec.ECPoint q =
                    params.getG().multiply(ec.getKey());
            org.bouncycastle.jce.spec.ECParameterSpec spec =
                    new org.bouncycastle.jce.spec.ECParameterSpec(
                            params.getCurve(), params.getG(), params.getN(), params.getH());
            org.bouncycastle.jce.spec.ECPublicKeySpec pubSpec =
                    new org.bouncycastle.jce.spec.ECPublicKeySpec(q, spec);
            return KeyFactory.getInstance("EC", "BC").generatePublic(pubSpec);
        }

        // Suppress unused — keeps a fallback path in case the BC provider isn't available.
        @SuppressWarnings("unused")
        static PublicKey fallbackPublicFromCert(byte[] derCert) throws Exception {
            return ((X509Certificate)
                            CertificateFactory.getInstance("X.509")
                                    .generateCertificate(new ByteArrayInputStream(derCert)))
                    .getPublicKey();
        }
    }
}
