package com.corp.pqc;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

/** One entity's two independent key pairs. */
public record HybridKeys(KeyPair rsa, KeyPair mlDsa) {

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    /** @param mlDsaName "ML-DSA-65" or "ML-DSA-87" */
    public static HybridKeys generate(String mlDsaName) throws GeneralSecurityException {
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA", "BC");
        rsa.initialize(2048);
        KeyPairGenerator mlDsa = KeyPairGenerator.getInstance(mlDsaName, "BC");
        return new HybridKeys(rsa.generateKeyPair(), mlDsa.generateKeyPair());
    }
}
