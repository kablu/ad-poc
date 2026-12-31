package com.corp.pqc;

import java.math.BigInteger;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Set;

import org.bouncycastle.asn1.pkcs.Attribute;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.asn1.x509.SubjectAltPublicKeyInfo;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.ContentVerifierProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;

/**
 * A CA that puts two signatures in one certificate (ITU-T X.509 2019 alternative signature, "Catalyst"):
 * RSA in the normal signature field, ML-DSA in the non-critical altSignatureValue extension.
 */
public final class HybridCa {

    private static final Set<String> ALLOWED_ALT_KEYS = Set.of("ML-DSA-65", "ML-DSA-87");
    private static final int MIN_RSA_BITS = 2048;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final HybridKeys keys;
    private final X509CertificateHolder certificate;

    private HybridCa(HybridKeys keys, X509CertificateHolder certificate) {
        this.keys = keys;
        this.certificate = certificate;
    }

    public X509CertificateHolder certificate() {
        return certificate;
    }

    /** Self-signed root. */
    public static HybridCa createRoot(String name, HybridKeys keys) throws Exception {
        X500Name dn = new X500Name(name);
        return new HybridCa(keys, sign(dn, spki(keys.rsa().getPublic()), keys, dn,
                spki(keys.rsa().getPublic()), spki(keys.mlDsa().getPublic()),
                new BasicConstraints(true), Duration.ofDays(3650)));
    }

    /** Sub CA that can only issue end-user certificates. */
    public HybridCa createSubCa(String name, HybridKeys subKeys) throws Exception {
        return new HybridCa(subKeys, issue(new X500Name(name),
                spki(subKeys.rsa().getPublic()), spki(subKeys.mlDsa().getPublic()),
                new BasicConstraints(0), Duration.ofDays(1825)));
    }

    /** CSR carrying both public keys, signed by both private keys. */
    public static PKCS10CertificationRequest createCsr(String name, HybridKeys keys) throws Exception {
        return new JcaPKCS10CertificationRequestBuilder(new X500Name(name), keys.rsa().getPublic())
                .build(rsaSigner(keys.rsa().getPrivate()), spki(keys.mlDsa().getPublic()),
                        mlDsaSigner(keys.mlDsa().getPrivate()));
    }

    /** RA checks plus issuance. The user must prove possession of both private keys. */
    public X509CertificateHolder issueFromCsr(PKCS10CertificationRequest csr) throws Exception {
        if (!csr.isSignatureValid(verifier(publicKey(csr.getSubjectPublicKeyInfo())))) {
            throw new IllegalArgumentException("CSR rejected: RSA signature is not valid");
        }
        if (!(publicKey(csr.getSubjectPublicKeyInfo()) instanceof RSAPublicKey rsa)
                || rsa.getModulus().bitLength() < MIN_RSA_BITS) {
            throw new IllegalArgumentException("CSR rejected: main key must be RSA " + MIN_RSA_BITS + " or larger");
        }
        if (!csr.hasAltPublicKey()) {
            throw new IllegalArgumentException("CSR rejected: no ML-DSA key, the hybrid profile needs both");
        }
        SubjectPublicKeyInfo alt = altKey(csr);
        PublicKey altKey = publicKey(alt);
        if (!ALLOWED_ALT_KEYS.contains(altKey.getAlgorithm())) {
            throw new IllegalArgumentException("CSR rejected: alternative key " + altKey.getAlgorithm() + " is not allowed");
        }
        if (!csr.isAltSignatureValid(verifier(altKey))) {
            throw new IllegalArgumentException("CSR rejected: ML-DSA signature is not valid");
        }
        return issue(csr.getSubject(), csr.getSubjectPublicKeyInfo(), alt,
                new BasicConstraints(false), Duration.ofDays(90));
    }

    private X509CertificateHolder issue(X500Name subject, SubjectPublicKeyInfo rsa, SubjectPublicKeyInfo mlDsa,
            BasicConstraints constraints, Duration validity) throws Exception {
        return sign(certificate.getSubject(), certificate.getSubjectPublicKeyInfo(), keys,
                subject, rsa, mlDsa, constraints, validity);
    }

    private static X509CertificateHolder sign(X500Name issuer, SubjectPublicKeyInfo issuerRsa, HybridKeys issuerKeys,
            X500Name subject, SubjectPublicKeyInfo rsa, SubjectPublicKeyInfo mlDsa,
            BasicConstraints constraints, Duration validity) throws Exception {
        Instant from = Instant.now().minus(Duration.ofMinutes(5));
        JcaX509ExtensionUtils ids = new JcaX509ExtensionUtils();
        X509v3CertificateBuilder builder = new X509v3CertificateBuilder(issuer, new BigInteger(127, RANDOM),
                Date.from(from), Date.from(from.plus(validity)), subject, rsa);
        builder.addExtension(Extension.basicConstraints, true, constraints);
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(constraints.isCA()
                ? KeyUsage.keyCertSign | KeyUsage.cRLSign : KeyUsage.digitalSignature));
        builder.addExtension(Extension.subjectKeyIdentifier, false, ids.createSubjectKeyIdentifier(rsa));
        builder.addExtension(Extension.authorityKeyIdentifier, false, ids.createAuthorityKeyIdentifier(issuerRsa));
        builder.addExtension(Extension.subjectAltPublicKeyInfo, false, new SubjectAltPublicKeyInfo(mlDsa));
        // ML-DSA signs first; RSA then signs everything, including the ML-DSA signature.
        // "false" = non-critical, so software that does not know these extensions skips them.
        return builder.build(rsaSigner(issuerKeys.rsa().getPrivate()), false,
                mlDsaSigner(issuerKeys.mlDsa().getPrivate()));
    }

    static ContentSigner rsaSigner(PrivateKey key) throws Exception {
        return new JcaContentSignerBuilder("SHA256withRSA").setProvider("BC").build(key);
    }

    static ContentSigner mlDsaSigner(PrivateKey key) throws Exception {
        return new JcaContentSignerBuilder(key.getAlgorithm()).setProvider("BC").build(key);
    }

    static ContentVerifierProvider verifier(PublicKey key) throws Exception {
        return new JcaContentVerifierProviderBuilder().setProvider("BC").build(key);
    }

    static PublicKey publicKey(SubjectPublicKeyInfo info) throws Exception {
        return new JcaPEMKeyConverter().setProvider("BC").getPublicKey(info);
    }

    static SubjectPublicKeyInfo spki(PublicKey key) {
        return SubjectPublicKeyInfo.getInstance(key.getEncoded());
    }

    private static SubjectPublicKeyInfo altKey(PKCS10CertificationRequest csr) {
        Attribute[] direct = csr.getAttributes(Extension.subjectAltPublicKeyInfo);
        if (direct.length == 1) {
            return SubjectPublicKeyInfo.getInstance(direct[0].getAttrValues().getObjectAt(0));
        }
        throw new IllegalArgumentException("CSR rejected: expected exactly one alternative public key");
    }
}
