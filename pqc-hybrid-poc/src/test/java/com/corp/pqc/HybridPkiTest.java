package com.corp.pqc;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class HybridPkiTest {

    private static HybridCa root;
    private static HybridCa sub;
    private static HybridKeys subKeys;
    private static HybridKeys userKeys;
    private static X509CertificateHolder user;

    @BeforeAll
    static void hierarchy() throws Exception {
        root = HybridCa.createRoot("CN=Root", HybridKeys.generate("ML-DSA-87"));
        subKeys = HybridKeys.generate("ML-DSA-65");
        sub = root.createSubCa("CN=Sub", subKeys);
        userKeys = HybridKeys.generate("ML-DSA-65");
        user = sub.issueFromCsr(HybridCa.createCsr("CN=User", userKeys));
    }

    @Test
    void oneCertificateHoldsBothKeysAndBothSignatures() {
        for (var oid : new org.bouncycastle.asn1.ASN1ObjectIdentifier[] {Extension.subjectAltPublicKeyInfo,
                Extension.altSignatureAlgorithm, Extension.altSignatureValue}) {
            assertNotNull(user.getExtension(oid));
            assertFalse(user.getExtension(oid).isCritical(), "must be non-critical for old clients");
        }
        assertTrue(user.getSignature().length == 256, "RSA-2048 signature");
    }

    @Test
    void oldAndNewClientsAcceptTheSameChain() {
        assertDoesNotThrow(() -> HybridVerifier.verifyLegacy(root.certificate(), sub.certificate(), user));
        assertDoesNotThrow(() -> HybridVerifier.verifyHybrid(root.certificate(), sub.certificate(), user));
    }

    /** Quantum attacker: has the Sub CA's RSA private key, but not its ML-DSA key. */
    @Test
    void brokenRsaFoolsOldClientButNotNewClient() throws Exception {
        HybridKeys attacker = HybridKeys.generate("ML-DSA-65");
        X509CertificateHolder wrongMlDsa = forged()
                .build(HybridCa.rsaSigner(subKeys.rsa().getPrivate()), false,
                        HybridCa.mlDsaSigner(attacker.mlDsa().getPrivate()));
        X509CertificateHolder noMlDsa = forged().build(HybridCa.rsaSigner(subKeys.rsa().getPrivate()));

        for (X509CertificateHolder fake : new X509CertificateHolder[] {wrongMlDsa, noMlDsa}) {
            assertDoesNotThrow(() -> HybridVerifier.verifyLegacy(root.certificate(), sub.certificate(), fake));
        }
        assertMessage("ML-DSA signature is not valid", wrongMlDsa);
        assertMessage("No ML-DSA signature", noMlDsa);
    }

    /** The other half: ML-DSA alone is not enough either. */
    @Test
    void brokenMlDsaAloneIsRejected() throws Exception {
        HybridKeys attacker = HybridKeys.generate("ML-DSA-65");
        X509CertificateHolder fake = forged().build(HybridCa.rsaSigner(attacker.rsa().getPrivate()), false,
                HybridCa.mlDsaSigner(subKeys.mlDsa().getPrivate()));
        assertThrows(GeneralSecurityException.class,
                () -> HybridVerifier.verifyHybrid(root.certificate(), sub.certificate(), fake));
    }

    @Test
    void rsaOnlyCsrIsRejected() throws Exception {
        PKCS10CertificationRequest csr =
                new JcaPKCS10CertificationRequestBuilder(new X500Name("CN=User"), userKeys.rsa().getPublic())
                        .build(HybridCa.rsaSigner(userKeys.rsa().getPrivate()));
        assertRejected("no ML-DSA key", csr);
    }

    @Test
    void csrWithSomeoneElsesMlDsaKeyIsRejected() throws Exception {
        HybridKeys other = HybridKeys.generate("ML-DSA-65");
        PKCS10CertificationRequest csr =
                new JcaPKCS10CertificationRequestBuilder(new X500Name("CN=User"), userKeys.rsa().getPublic())
                        .build(HybridCa.rsaSigner(userKeys.rsa().getPrivate()), HybridCa.spki(other.mlDsa().getPublic()),
                                HybridCa.mlDsaSigner(userKeys.mlDsa().getPrivate()));
        assertRejected("ML-DSA signature is not valid", csr);
    }

    @Test
    void weakMlDsaLevelIsRejected() throws Exception {
        assertRejected("is not allowed", HybridCa.createCsr("CN=User", HybridKeys.generate("ML-DSA-44")));
    }

    private static X509v3CertificateBuilder forged() throws Exception {
        Instant now = Instant.now();
        return new X509v3CertificateBuilder(sub.certificate().getSubject(), BigInteger.TEN,
                Date.from(now.minus(Duration.ofMinutes(1))), Date.from(now.plus(Duration.ofDays(1))),
                new X500Name("CN=Forged Admin"), HybridCa.spki(userKeys.rsa().getPublic()))
                .addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
    }

    private static void assertMessage(String text, X509CertificateHolder cert) {
        var error = assertThrows(GeneralSecurityException.class,
                () -> HybridVerifier.verifyHybrid(root.certificate(), sub.certificate(), cert));
        assertTrue(error.getMessage().contains(text), error.getMessage());
    }

    private static void assertRejected(String text, PKCS10CertificationRequest csr) {
        var error = assertThrows(IllegalArgumentException.class, () -> sub.issueFromCsr(csr));
        assertTrue(error.getMessage().contains(text), error.getMessage());
    }
}
