package com.corp.pqc;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;

/** Builds the hybrid hierarchy and writes certificates (no private keys) to target/hybrid. */
public final class HybridDemo {

    public static void main(String[] args) throws Exception {
        Path out = Files.createDirectories(Path.of(args.length > 0 ? args[0] : "target/hybrid"));

        HybridCa root = HybridCa.createRoot("O=PKI Lab,CN=Hybrid Root CA", HybridKeys.generate("ML-DSA-87"));
        HybridCa sub = root.createSubCa("O=PKI Lab,CN=Hybrid Sub CA", HybridKeys.generate("ML-DSA-65"));
        PKCS10CertificationRequest csr =
                HybridCa.createCsr("O=PKI Lab,CN=Test User", HybridKeys.generate("ML-DSA-65"));
        X509CertificateHolder user = sub.issueFromCsr(csr);

        HybridVerifier.verifyLegacy(root.certificate(), sub.certificate(), user);
        System.out.println("Old client (RSA only)       : OK");
        HybridVerifier.verifyHybrid(root.certificate(), sub.certificate(), user);
        System.out.println("New client (RSA and ML-DSA) : OK");

        write(out.resolve("root.crt"), root.certificate());
        write(out.resolve("sub.crt"), sub.certificate());
        write(out.resolve("user.csr"), csr);
        write(out.resolve("user.crt"), user);
        System.out.println("User certificate size       : " + user.getEncoded().length + " bytes");
        System.out.println("Files written to            : " + out.toAbsolutePath());
    }

    private static void write(Path file, Object pem) throws Exception {
        StringWriter text = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(text)) {
            writer.writeObject(pem);
        }
        Files.writeString(file, text.toString());
    }
}
