package com.company.ra.controller;

import com.company.ra.RAWebApplication;
import com.company.ra.dto.ADUserAttributes;
import com.company.ra.entity.CertificateRequest;
import com.company.ra.repository.CertificateRequestRepository;
import com.company.ra.service.CAIntegrationService;
import com.company.ra.service.CertificateRequestService;
import com.company.ra.service.JWTTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Goes through the real security filters with real JWTs; only the CA is mocked. */
@SpringBootTest(classes = RAWebApplication.class, properties = {
    "spring.datasource.url=jdbc:h2:mem:approval",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa",
    "spring.datasource.password=",
    "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@AutoConfigureMockMvc
class RequestApprovalTest {

    @Autowired private MockMvc mvc;
    @Autowired private JWTTokenService tokens;
    @Autowired private CertificateRequestRepository repository;
    @Autowired private CertificateRequestService requests;
    @MockitoBean private CAIntegrationService ca;

    private String id;

    @BeforeEach
    void pendingRequest() {
        id = "REQ-" + UUID.randomUUID();
        CertificateRequest request = new CertificateRequest();
        request.setRequestId(id);
        request.setUsername("jdoe");
        request.setCsrPem("csr");
        request.setCertificateType("DOCUMENT_SIGNING");
        request.setSubjectDN("CN=J Doe");
        request.setStatus("PENDING");
        request.setSubmittedAt(Instant.now());
        request.setPublicKeyHash(id);
        repository.save(request);
    }

    private ResultActions call(String action, String user, String role, String body) throws Exception {
        ADUserAttributes attributes = new ADUserAttributes();
        attributes.setUsername(user);
        attributes.setRoles(List.of(role));
        var request = post("/api/v1/certificates/requests/" + id + "/" + action)
            .header("Authorization", "Bearer " + tokens.generateToken(attributes));
        return mvc.perform(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void caIssues() {
        when(ca.submitToCA(any())).thenAnswer(call -> {
            requests.markAsIssued(id, id, "pem");
            return true;
        });
    }

    private CertificateRequest stored() {
        return repository.findByRequestId(id).orElseThrow();
    }

    @Test
    void officerApprovesAndCertificateIsIssued() throws Exception {
        caIssues();
        call("approve", "officer", "RA_OFFICER", "{\"comments\":\"ID checked\"}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ISSUED"));

        assertThat(stored().getApprovedBy()).isEqualTo("officer");
        assertThat(stored().getComments()).isEqualTo("ID checked");
    }

    @Test
    void approvesWithoutABodyButOnlyOnce() throws Exception {
        caIssues();
        call("approve", "admin", "RA_ADMIN", null).andExpect(status().isOk());
        call("approve", "admin", "RA_ADMIN", null).andExpect(status().isConflict());
        call("reject", "admin", "RA_ADMIN", "{\"reason\":\"late\"}").andExpect(status().isConflict());
        verify(ca).submitToCA(any());
    }

    @Test
    void nobodyApprovesTheirOwnRequest() throws Exception {
        call("approve", "JDoe", "RA_OFFICER", null)
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.error").value("You cannot approve your own certificate request"));

        assertThat(stored().getStatus()).isEqualTo("PENDING");
        verify(ca, never()).submitToCA(any());
    }

    @Test
    void otherRolesCannotDecide() throws Exception {
        for (String role : List.of("RA_OPERATOR", "AUDITOR", "END_ENTITY")) {
            call("approve", "other", role, null).andExpect(status().isForbidden());
            call("reject", "other", role, "{\"reason\":\"no\"}").andExpect(status().isForbidden());
        }
        assertThat(stored().getStatus()).isEqualTo("PENDING");
    }

    @Test
    void requiresAToken() throws Exception {
        mvc.perform(post("/api/v1/certificates/requests/" + id + "/approve")).andExpect(status().isUnauthorized());
    }

    @Test
    void requestCanBeApprovedAgainAfterCaFailure() throws Exception {
        when(ca.submitToCA(any())).thenReturn(false);
        call("approve", "officer", "RA_OFFICER", null)
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.status").value("PENDING"));
        assertThat(stored().getApprovedBy()).isNull();

        caIssues();
        call("approve", "officer", "RA_OFFICER", null).andExpect(status().isOk());
    }

    @Test
    void rejectsWithAReason() throws Exception {
        call("reject", "officer", "RA_OFFICER", "{\"reason\":\" \"}").andExpect(status().isBadRequest());
        call("reject", "officer", "RA_OFFICER", "{\"reason\":\"Wrong department\"}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(stored().getRejectionReason()).isEqualTo("Wrong department");
    }

    @Test
    void unknownRequestIsNotFound() throws Exception {
        id = "REQ-missing";
        call("approve", "officer", "RA_OFFICER", null).andExpect(status().isNotFound());
    }

    @Test
    void ownerReadsTheirRequestWithAToken() throws Exception {
        ADUserAttributes owner = new ADUserAttributes();
        owner.setUsername("jdoe");
        owner.setRoles(List.of("END_ENTITY"));
        mvc.perform(get("/api/v1/certificates/requests/" + id)
                .header("Authorization", "Bearer " + tokens.generateToken(owner)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING"));
    }
}
