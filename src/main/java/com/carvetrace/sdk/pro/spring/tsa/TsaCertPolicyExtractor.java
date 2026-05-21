/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tsa;

import java.util.logging.Level;
import java.util.logging.Logger;
import org.bouncycastle.asn1.x509.CertificatePolicies;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.PolicyInformation;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.tsp.TimeStampToken;

/**
 * SERVICE_MODE TSA-hardening O1 — extract the qualification OID from an RFC 3161
 * token's signing certificate at anchor time.
 *
 * <p>What this is : the producer-side parser the {@code TsaScheduler} calls right
 * after the TSA returns a paid token, before persisting the {@code TsaAnchor} to the
 * anchor store. It opens the token, finds the signing cert in the embedded
 * certificates, reads the cert's {@code certificate-policies} X.509 extension, and
 * returns the most-informative policy OID found. The OID is stored as a string on
 * the report-side TsaAnchor's {@code qualification_oid} field (NOT on the chain-side
 * ExternalTimeAnchor event — that's Path A from the O1 RECON).
 *
 * <p>Semantics (mirroring the {@code qualification_oid} field's documented contract
 * in {@code carve_report.proto}) :
 *
 * <ul>
 *   <li>Returns the OID matching {@link #EIDAS_QUALIFIED_OID_PREFIX} if present
 *       (the preferred outcome — eIDAS QTST anchor, qualified electronic time stamp).
 *   <li>Otherwise returns the first policy OID found (so non-eIDAS qualification
 *       schemes are captured informatively — the auditor sees the actual OID and
 *       can cross-check ; consumer code decides whether to honour it).
 *   <li>Returns {@code ""} (empty) when the cert has no {@code certificate-policies}
 *       extension at all — this is the FreeTSA / generic-commercial-TSA outcome.
 *   <li>Returns {@code ""} on any parse failure — qualification is best-effort
 *       metadata, never a hard requirement. A failure to extract MUST NOT prevent
 *       the anchor from landing ; the chain-side {@code rfc3161_token} bytes are
 *       the cryptographic ground truth and remain fully intact.
 * </ul>
 *
 * <p><strong>Preimage statement.</strong> This class READS the token bytes, never
 * mutates them. The chain-side {@code rfc3161_token} stored in
 * {@code ExternalTimeAnchor} (a signed lifecycle event with stable schema_hash) is
 * untouched. The returned OID is metadata stored separately on the report-side
 * {@code TsaAnchor} which has no schema_hash constant. No signed preimage is
 * touched ; cross-impl byte-identity preserved by construction.
 */
public final class TsaCertPolicyExtractor {

    private static final Logger LOG = Logger.getLogger(TsaCertPolicyExtractor.class.getName());

    /**
     * ETSI 319 422 OID family prefix — covers QTST ({@code 0.4.0.194112.1.1},
     * qualified electronic time stamp under eIDAS) and adjacent policies. A cert
     * carrying any OID under this prefix is presumed to claim eIDAS qualification
     * status under whichever member-state scheme issued it.
     */
    public static final String EIDAS_QUALIFIED_OID_PREFIX = "0.4.0.194112.";

    private TsaCertPolicyExtractor() {}

    /**
     * Parse the token's signing cert and return its most-informative
     * certificate-policy OID, or empty string if none / on parse failure.
     */
    public static String extractQualificationOid(byte[] tokenDer) {
        if (tokenDer == null || tokenDer.length == 0) {
            return "";
        }
        try {
            TimeStampToken token = new TimeStampToken(new CMSSignedData(tokenDer));
            X509CertificateHolder signingCert = findSigningCertHolder(token);
            if (signingCert == null) {
                return "";
            }
            Extension policiesExt = signingCert.getExtension(Extension.certificatePolicies);
            if (policiesExt == null) {
                return ""; // FreeTSA / commercial-TSA-without-policy-OID case
            }
            CertificatePolicies policies =
                    CertificatePolicies.getInstance(policiesExt.getParsedValue());
            PolicyInformation[] entries = policies.getPolicyInformation();
            if (entries == null || entries.length == 0) {
                return "";
            }
            // Prefer the eIDAS OID family if any policy in the list matches ; otherwise
            // fall back to the first policy OID present (informative for non-eIDAS
            // qualification schemes).
            String fallback = "";
            for (PolicyInformation pi : entries) {
                String oid = pi.getPolicyIdentifier().getId();
                if (oid.startsWith(EIDAS_QUALIFIED_OID_PREFIX)) {
                    return oid;
                }
                if (fallback.isEmpty()) {
                    fallback = oid;
                }
            }
            return fallback;
        } catch (Exception e) {
            // Best-effort metadata — a parse failure does not block the anchor.
            LOG.log(
                    Level.FINE,
                    "TsaCertPolicyExtractor : could not parse policy OID from TSA token ("
                            + tokenDer.length + " bytes) : " + e.getMessage());
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    private static X509CertificateHolder findSigningCertHolder(TimeStampToken token) {
        try {
            var matches = token.getCertificates().getMatches(token.getSID());
            for (Object o : matches) {
                return (X509CertificateHolder) o;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
