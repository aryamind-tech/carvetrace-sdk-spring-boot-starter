/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.util.Date;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.CertificatePolicies;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.PolicyInformation;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.DigestCalculatorProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.bouncycastle.tsp.TSPAlgorithms;
import org.bouncycastle.tsp.TimeStampRequest;
import org.bouncycastle.tsp.TimeStampRequestGenerator;
import org.bouncycastle.tsp.TimeStampResponse;
import org.bouncycastle.tsp.TimeStampResponseGenerator;
import org.bouncycastle.tsp.TimeStampToken;
import org.bouncycastle.tsp.TimeStampTokenGenerator;
import org.junit.jupiter.api.Test;

/**
 * Pins the SERVICE_MODE TSA-hardening O1 cert-policy-OID extractor contract :
 *
 * <ul>
 *   <li>A TSA signing cert carrying the eIDAS QTST policy OID
 *       ({@code 0.4.0.194112.1.1}) → returns that exact OID.
 *   <li>A TSA signing cert with NO certificate-policies extension (the FreeTSA /
 *       generic-commercial outcome) → returns the empty string.
 *   <li>A TSA signing cert with a non-eIDAS policy OID → returns that OID
 *       (informative fallback, not a silent empty).
 *   <li>A cert with BOTH a non-eIDAS policy AND the eIDAS QTST policy →
 *       the eIDAS OID is preferred (most-informative qualification claim).
 *   <li>Garbage / non-token bytes → empty string (best-effort metadata, never blocks
 *       the anchor from landing).
 * </ul>
 *
 * <p>Tokens are built in memory using BouncyCastle's {@link TimeStampTokenGenerator}
 * (same pattern as carvetrace-verify's {@code TestTsa}) — no real TSA round-trip.
 */
class TsaCertPolicyExtractorTest {

    private static final String EIDAS_QTST_OID = "0.4.0.194112.1.1";
    private static final String NON_EIDAS_OID = "1.3.6.1.4.1.4146.1.10"; // arbitrary sample

    @Test
    void extracts_eidas_qtst_oid_when_present() throws Exception {
        byte[] tokenDer = buildTokenWithPolicies(new String[] {EIDAS_QTST_OID});
        assertEquals(EIDAS_QTST_OID, TsaCertPolicyExtractor.extractQualificationOid(tokenDer));
    }

    @Test
    void returns_empty_when_no_policies_extension() throws Exception {
        byte[] tokenDer = buildTokenWithPolicies(null); // no policies extension
        assertEquals("", TsaCertPolicyExtractor.extractQualificationOid(tokenDer));
    }

    @Test
    void returns_non_eidas_oid_informatively_when_only_other_policy_present() throws Exception {
        byte[] tokenDer = buildTokenWithPolicies(new String[] {NON_EIDAS_OID});
        assertEquals(NON_EIDAS_OID, TsaCertPolicyExtractor.extractQualificationOid(tokenDer));
    }

    @Test
    void prefers_eidas_oid_when_both_present() throws Exception {
        byte[] tokenDer = buildTokenWithPolicies(new String[] {NON_EIDAS_OID, EIDAS_QTST_OID});
        assertEquals(EIDAS_QTST_OID, TsaCertPolicyExtractor.extractQualificationOid(tokenDer));
    }

    @Test
    void returns_empty_on_garbage_input() {
        assertEquals("", TsaCertPolicyExtractor.extractQualificationOid(new byte[] {1, 2, 3, 4}));
    }

    @Test
    void returns_empty_on_null_or_empty_input() {
        assertEquals("", TsaCertPolicyExtractor.extractQualificationOid(null));
        assertEquals("", TsaCertPolicyExtractor.extractQualificationOid(new byte[0]));
    }

    @Test
    void caller_can_derive_is_eidas_qualified_from_oid_prefix() throws Exception {
        // The proto comment documents this derivation. Pin it here :
        //   is_qualified = !oid.isEmpty() && oid.startsWith("0.4.0.194112.")
        String qOid = TsaCertPolicyExtractor.extractQualificationOid(
                buildTokenWithPolicies(new String[] {EIDAS_QTST_OID}));
        assertTrue(!qOid.isEmpty()
                && qOid.startsWith(TsaCertPolicyExtractor.EIDAS_QUALIFIED_OID_PREFIX),
                "qualified-token OID derives to is_qualified=true");

        String nonQOid = TsaCertPolicyExtractor.extractQualificationOid(
                buildTokenWithPolicies(null));
        assertTrue(nonQOid.isEmpty()
                || !nonQOid.startsWith(TsaCertPolicyExtractor.EIDAS_QUALIFIED_OID_PREFIX),
                "no-policies token derives to is_qualified=false (FreeTSA case)");
    }

    /**
     * Build a minimal RFC 3161 TimeStampToken in memory whose signing cert carries the
     * supplied policy OIDs in a {@code certificate-policies} extension. Pass null /
     * empty array to omit the extension entirely.
     */
    private static byte[] buildTokenWithPolicies(String[] policyOids) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        X500Name name = new X500Name("CN=test-tsa,O=carvetrace-test");
        long now = System.currentTimeMillis();
        X509v3CertificateBuilder builder =
                new JcaX509v3CertificateBuilder(
                        name,
                        BigInteger.valueOf(now),
                        new Date(now - 60_000),
                        new Date(now + 3_600_000),
                        name,
                        kp.getPublic());
        JcaX509ExtensionUtils extUtils = new JcaX509ExtensionUtils();
        builder.addExtension(
                Extension.subjectKeyIdentifier,
                false,
                extUtils.createSubjectKeyIdentifier(kp.getPublic()));
        // BC's TimeStampTokenGenerator requires the signing cert to advertise the
        // id-kp-timeStamping EKU. This is part of being a "real" TSA cert ; doesn't
        // affect the certificate-policies extension under test.
        builder.addExtension(
                Extension.extendedKeyUsage,
                true,
                new ExtendedKeyUsage(KeyPurposeId.id_kp_timeStamping));
        if (policyOids != null && policyOids.length > 0) {
            PolicyInformation[] entries = new PolicyInformation[policyOids.length];
            for (int i = 0; i < policyOids.length; i++) {
                entries[i] = new PolicyInformation(new ASN1ObjectIdentifier(policyOids[i]));
            }
            builder.addExtension(
                    Extension.certificatePolicies, false, new CertificatePolicies(entries));
        }
        ContentSigner signer =
                new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
        X509CertificateHolder certHolder = builder.build(signer);

        DigestCalculatorProvider digCalcProv = new JcaDigestCalculatorProviderBuilder().build();
        TimeStampTokenGenerator gen =
                new TimeStampTokenGenerator(
                        new JcaSignerInfoGeneratorBuilder(digCalcProv).build(signer, certHolder),
                        digCalcProv.get(new AlgorithmIdentifier(TSPAlgorithms.SHA256)),
                        new ASN1ObjectIdentifier("1.2.3.4.5"));
        gen.addCertificates(
                new org.bouncycastle.util.CollectionStore<>(java.util.List.of(certHolder)));

        TimeStampRequestGenerator reqGen = new TimeStampRequestGenerator();
        reqGen.setCertReq(true);
        byte[] sha256OfNothing =
                MessageDigest.getInstance("SHA-256").digest(new byte[] {0x00});
        TimeStampRequest req =
                reqGen.generate(TSPAlgorithms.SHA256, sha256OfNothing, BigInteger.valueOf(1234L));
        TimeStampResponseGenerator respGen =
                new TimeStampResponseGenerator(gen, TSPAlgorithms.ALLOWED);
        TimeStampResponse resp =
                respGen.generate(req, BigInteger.valueOf(5678L), new Date(now));
        TimeStampToken token = resp.getTimeStampToken();
        return token.getEncoded();
    }
}
