package com.company.ra.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;

/**
 * Configuration for the RestTemplate used to call EJBCA
 */
@Configuration
public class RestTemplateConfig {

    /**
     * RestTemplate that authenticates with the RA client certificate and trusts only
     * the CA behind EJBCA's TLS certificate. It is lazy so that the application can
     * start before ejbca/setup.sh has created the certificates.
     */
    @Bean
    @Lazy
    public RestTemplate ejbcaRestTemplate(
            @Value("${ca.ejbca.clientKeystore}") Path clientKeystore,
            @Value("${ca.ejbca.clientKeystorePassword}") String clientKeystorePassword,
            @Value("${ca.ejbca.trustedCa}") Path trustedCa) throws GeneralSecurityException, IOException {

        HttpClient httpClient = HttpClient.newBuilder()
            .sslContext(sslContext(clientKeystore, clientKeystorePassword.toCharArray(), trustedCa))
            .connectTimeout(Duration.ofSeconds(10))
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(30));
        return new RestTemplate(factory);
    }

    private static SSLContext sslContext(Path clientKeystore, char[] password, Path trustedCa)
            throws GeneralSecurityException, IOException {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(clientKeystore)) {
            keyStore.load(in, password);
        }
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keyStore, password);

        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        try (InputStream in = Files.newInputStream(trustedCa)) {
            trustStore.setCertificateEntry("ejbca-tls-ca",
                CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory trustManagers =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);
        return sslContext;
    }
}
