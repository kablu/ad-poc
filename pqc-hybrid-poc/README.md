# Hybrid certificate POC: RSA + ML-DSA in one certificate

One X.509 certificate with two public keys and two CA signatures (ITU-T X.509 2019 alternative signature, also called "Catalyst").

| | Normal field (old clients) | Non-critical extension (new clients) |
|---|---|---|
| User key | RSA-2048 | `subjectAltPublicKeyInfo` (2.5.29.72): ML-DSA-65 |
| CA signature | SHA256withRSA | `altSignatureAlgorithm` / `altSignatureValue` (2.5.29.73 / .74): ML-DSA |

Hierarchy: Root (RSA-2048 + ML-DSA-87) -> Sub CA (RSA-2048 + ML-DSA-65) -> User.

## Run

Needs Java 17+ and Maven.

```bash
mvn test
```

```bash
mvn compile exec:java
```

The demo writes `root.crt`, `sub.crt`, `user.csr` and `user.crt` to `target/hybrid`. Any OpenSSL can check the RSA side:

```bash
openssl verify -CAfile target/hybrid/root.crt -untrusted target/hybrid/sub.crt target/hybrid/user.crt
```

## Code

- `HybridCa`: root, Sub CA, hybrid CSR, RA checks and issuance
- `HybridVerifier`: `verifyLegacy` (RSA only) and `verifyHybrid` (RSA and ML-DSA both mandatory)
- `HybridPkiTest`: includes an attacker who has the Sub CA's RSA private key

## Limits

- An old client gets no quantum protection: a certificate forged with a broken RSA key still passes `verifyLegacy`.
- `verifyHybrid` must reject a certificate whose ML-DSA part is missing. Treating it as optional removes the protection.
- Mainstream TLS stacks do not check these extensions. Use this where you control the verifier.
- POC only: keys live in memory, and there is no CRL/OCSP, HSM or audit log.
- Separate module because the RA application uses Bouncy Castle 1.70, which has no ML-DSA.
