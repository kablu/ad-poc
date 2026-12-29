package com.company.ra.service;

import com.company.ra.entity.CertificateRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CAIntegrationServiceTest {

    private static final String BASE = "https://ejbca.test/v1";
    /** Self-signed test certificate: CN=Test CA,O=Corp Lab,C=IN, serial 0xABC123. */
    private static final String CERT = "MIIBqTCCAU+gAwIBAgIEAKvBIzAKBggqhkjOPQQDAjAyMQswCQYDVQQGEwJJTjERMA8GA1UECgwIQ29ycCBMYWIxEDAOBgNVBAMMB1Rlc3QgQ0EwHhcNMjYxMjI5MDQzMTQ3WhcNMzYxMjI2MDQzMTQ3WjAyMQswCQYDVQQGEwJJTjERMA8GA1UECgwIQ29ycCBMYWIxEDAOBgNVBAMMB1Rlc3QgQ0EwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAR03kx/vnPR+Zg0QUMI0uoQ6837WVEZx8AfTMt7Vx9cIP1o6qE1iHeVB4oQbOdUBAeN7hbgduz5pQtQb1CMbZhLo1MwUTAdBgNVHQ4EFgQUdLrO6nXGZoDSH4z3IN0xaF/WuAgwHwYDVR0jBBgwFoAUdLrO6nXGZoDSH4z3IN0xaF/WuAgwDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNIADBFAiAQd/1b/MtAZTelf8l0BRyTQnr7xdCtmw5ZMv3/uXKnEQIhAKCmwhmzWzsTntmSas3JvZUjh4gRI9bhwkMXANkp6vv4";

    private final CertificateRequestService requests = mock(CertificateRequestService.class);
    private MockRestServiceServer ejbca;
    private CAIntegrationService service;
    private CertificateRequest request;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        ejbca = MockRestServiceServer.createServer(restTemplate);
        service = new CAIntegrationService(restTemplate, requests, BASE, "Corp CA", "CP", "EEP");
        request = new CertificateRequest("REQ-1", "alice", "csr", "USER_AUTHENTICATION", "CN=alice");
    }

    @Test
    void submitToCA_storesIssuedCertificateAsPem() {
        ejbca.expect(requestTo(BASE + "/certificate/pkcs10enroll"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.username").value("alice"))
            .andExpect(jsonPath("$.certificate_profile_name").value("CP"))
            .andExpect(jsonPath("$.end_entity_profile_name").value("EEP"))
            .andRespond(withSuccess("{\"certificate\":\"" + CERT + "\"}", MediaType.APPLICATION_JSON));

        service.submitToCA(request);

        ArgumentCaptor<String> pem = ArgumentCaptor.forClass(String.class);
        verify(requests).markAsIssued(eq("REQ-1"), eq("ABC123"), pem.capture());
        assertThat(pem.getValue()).startsWith("-----BEGIN CERTIFICATE-----\n").endsWith("-----END CERTIFICATE-----\n");
    }

    @Test
    void submitToCA_marksRequestFailedWhenEjbcaRefuses() {
        ejbca.expect(requestTo(BASE + "/certificate/pkcs10enroll")).andRespond(withStatus(HttpStatus.BAD_REQUEST));

        service.submitToCA(request);

        verify(requests).markAsIssueFailed("REQ-1");
        verify(requests, never()).markAsIssued(any(), any(), any());
    }

    @Test
    void revokeCertificate_addressesCertificateByIssuerAndSerial() {
        request.setCertificateSerialNumber("ABC123");
        request.setCertificatePem("-----BEGIN CERTIFICATE-----\n" + CERT + "\n-----END CERTIFICATE-----\n");
        ejbca.expect(requestTo(BASE + "/certificate/CN=Test%20CA,O=Corp%20Lab,C=IN/ABC123/revoke?reason=SUPERSEDED"))
            .andExpect(method(HttpMethod.PUT)).andRespond(withSuccess());

        assertThat(service.revokeCertificate(request, "SUPERSEDED")).isTrue();
    }
}
