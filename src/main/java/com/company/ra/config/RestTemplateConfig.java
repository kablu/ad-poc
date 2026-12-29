package com.company.ra.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * RestTemplate for the EJBCA REST API. EJBCA identifies the RA by its client certificate (mTLS),
 * and only the configured CA is trusted for the EJBCA server certificate.
 */
@Configuration
public class RestTemplateConfig {

    @Bean
    public RestTemplate ejbcaRestTemplate(
            @Value("${ejbca.client-keystore}") Resource clientKeystore,
            @Value("${ejbca.client-keystore-password}") String clientKeystorePassword,
            @Value("${ejbca.trusted-ca}") Resource trustedCa) throws IOException, GeneralSecurityException {

        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = clientKeystore.getInputStream()) {
            keyStore.load(in, clientKeystorePassword.toCharArray());
        }
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keyStore, clientKeystorePassword.toCharArray());

        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        try (InputStream in = trustedCa.getInputStream()) {
            trustStore.setCertificateEntry("ejbca",
                CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);

        HttpClient httpClient = HttpClient.newBuilder()
            .sslContext(sslContext)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(30));
        return new RestTemplate(factory);
    }
}
