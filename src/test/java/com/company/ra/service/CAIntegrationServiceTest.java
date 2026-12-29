package com.company.ra.service;

import com.company.ra.entity.CertificateRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CAIntegrationServiceTest {

    private static final String BASE = "https://ejbca.test/v1";
    private static final String CERT_URL = BASE + "/certificate/CN=RA%20Issuing%20CA,O=Company,C=IN/0A1B";

    private final CertificateRequestService requests = mock(CertificateRequestService.class);
    private MockRestServiceServer ejbca;
    private CAIntegrationService service;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        ejbca = MockRestServiceServer.createServer(restTemplate);
        service = new CAIntegrationService(restTemplate, requests);
        ReflectionTestUtils.setField(service, "baseUrl", BASE);
        ReflectionTestUtils.setField(service, "caName", "RA-Issuing-CA");
        ReflectionTestUtils.setField(service, "issuerDn", "CN=RA Issuing CA,O=Company,C=IN");
        ReflectionTestUtils.setField(service, "endEntityProfile", "RA_END_ENTITY");
        ReflectionTestUtils.setField(service, "certificateProfilePrefix", "RA_");
    }

    private static CertificateRequest request() {
        CertificateRequest request = new CertificateRequest();
        request.setRequestId("REQ-1");
        request.setUsername("jdoe");
        request.setCsrPem("csr");
        request.setCertificateType("USER_AUTHENTICATION");
        return request;
    }

    @Test
    void enrolsAndStoresTheIssuedCertificate() {
        ejbca.expect(requestTo(BASE + "/certificate/pkcs10enroll"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.username").value("jdoe"))
            .andExpect(jsonPath("$.certificate_profile_name").value("RA_USER_AUTHENTICATION"))
            .andExpect(jsonPath("$.certificate_authority_name").value("RA-Issuing-CA"))
            .andRespond(withSuccess("{\"certificate\":\"AQID\",\"serial_number\":\"0A1B\"}", MediaType.APPLICATION_JSON));

        assertThat(service.submitToCA(request())).isTrue();
        verify(requests).markAsIssued("REQ-1", "0A1B",
            "-----BEGIN CERTIFICATE-----\nAQID\n-----END CERTIFICATE-----\n");
    }

    @Test
    void rejectedEnrolmentIsNotMarkedAsIssued() {
        ejbca.expect(requestTo(BASE + "/certificate/pkcs10enroll")).andRespond(withBadRequest());

        assertThat(service.submitToCA(request())).isFalse();
        verify(requests, never()).markAsIssued(any(), any(), any());
    }

    @Test
    void revokesByIssuerAndSerial() {
        ejbca.expect(requestTo(CERT_URL + "/revoke?reason=KEY_COMPROMISE"))
            .andExpect(method(HttpMethod.PUT))
            .andRespond(withSuccess("{\"revoked\":true}", MediaType.APPLICATION_JSON));

        assertThat(service.revokeCertificate("0A1B", "keyCompromise", "officer")).isTrue();
        ejbca.verify();
    }

    @Test
    void reportsStatus() {
        ejbca.expect(requestTo(CERT_URL + "/revocationstatus"))
            .andRespond(withSuccess("{\"revoked\":true}", MediaType.APPLICATION_JSON));

        assertThat(service.checkCertificateStatus("0A1B")).isEqualTo("REVOKED");
    }

    @Test
    void neverSendsAReasonThatWouldLiftARevocation() {
        assertThat(CAIntegrationService.toEjbcaReason("REMOVE_FROM_CRL")).isEqualTo("UNSPECIFIED");
        assertThat(CAIntegrationService.toEjbcaReason("employee left")).isEqualTo("UNSPECIFIED");
        assertThat(CAIntegrationService.toEjbcaReason("cessation of operation")).isEqualTo("CESSATION_OF_OPERATION");
    }
}
