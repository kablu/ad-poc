package com.corp.pqc;

import java.security.GeneralSecurityException;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.SubjectAltPublicKeyInfo;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;

/** The same chain, checked the way an old client and an upgraded client would. */
public final class HybridVerifier {

    private HybridVerifier() {
    }

    /** Old client: the JDK's own path validation. It sees RSA only and skips the ML-DSA extensions. */
    public static void verifyLegacy(X509CertificateHolder root, X509CertificateHolder sub, X509CertificateHolder user)
            throws Exception {
        JcaX509CertificateConverter converter = new JcaX509CertificateConverter();
        List<X509Certificate> path = List.of(converter.getCertificate(user), converter.getCertificate(sub));
        PKIXParameters params = new PKIXParameters(Set.of(new TrustAnchor(converter.getCertificate(root), null)));
        params.setRevocationEnabled(false); // no CRL/OCSP in this POC
        CertPathValidator.getInstance("PKIX")
                .validate(CertificateFactory.getInstance("X.509").generateCertPath(new ArrayList<>(path)), params);
    }

    /** Upgraded client: everything the old client checks, and a mandatory valid ML-DSA signature on every link. */
    public static void verifyHybrid(X509CertificateHolder root, X509CertificateHolder sub, X509CertificateHolder user)
            throws Exception {
        verifyLegacy(root, sub, user);
        requireAltSignature(sub, root);
        requireAltSignature(user, sub);
    }

    private static void requireAltSignature(X509CertificateHolder cert, X509CertificateHolder issuer) throws Exception {
        // Missing must be a failure. Otherwise an attacker who broke RSA just leaves the ML-DSA part out.
        if (cert.getExtension(Extension.altSignatureValue) == null
                || cert.getExtension(Extension.altSignatureAlgorithm) == null) {
            throw new GeneralSecurityException("No ML-DSA signature on " + cert.getSubject());
        }
        SubjectAltPublicKeyInfo alt = SubjectAltPublicKeyInfo.fromExtensions(issuer.getExtensions());
        if (alt == null) {
            throw new GeneralSecurityException("Issuer has no ML-DSA key: " + issuer.getSubject());
        }
        SubjectPublicKeyInfo key = SubjectPublicKeyInfo.getInstance(alt.toASN1Primitive());
        if (!cert.isAlternativeSignatureValid(HybridCa.verifier(HybridCa.publicKey(key)))) {
            throw new GeneralSecurityException("ML-DSA signature is not valid on " + cert.getSubject());
        }
    }
}
