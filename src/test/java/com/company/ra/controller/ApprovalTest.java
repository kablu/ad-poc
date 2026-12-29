package com.company.ra.controller;

import com.company.ra.entity.CertificateRequest;
import com.company.ra.service.ActiveDirectoryService;
import com.company.ra.service.AuditLogService;
import com.company.ra.service.CAIntegrationService;
import com.company.ra.service.CSRValidationService;
import com.company.ra.service.CertificateRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApprovalTest {

    @Mock private CSRValidationService csrValidationService;
    @Mock private CertificateRequestService requests;
    @Mock private ActiveDirectoryService activeDirectoryService;
    @Mock private CAIntegrationService ca;
    @Mock private AuditLogService auditLogService;
    @InjectMocks private CertificateRequestController controller;

    private final CertificateRequest request =
        new CertificateRequest("REQ-1", "alice@corp.local", "csr", "USER_AUTHENTICATION", "CN=alice");

    @BeforeEach
    void setUp() {
        when(requests.getRequest("REQ-1")).thenReturn(request);
    }

    @Test
    void officerCannotApproveOwnRequest() {
        assertThat(controller.approveRequest("REQ-1", user("Alice@corp.local")).getStatusCode().value()).isEqualTo(403);
        verify(requests, never()).approveRequest(any(), any());
        verify(ca, never()).submitToCA(any());
    }

    @Test
    void requestThatIsNoLongerPendingIsNotSentToCa() {
        when(requests.approveRequest("REQ-1", "officer")).thenThrow(new IllegalStateException("not PENDING"));
        assertThat(controller.approveRequest("REQ-1", user("officer")).getStatusCode().value()).isEqualTo(409);
        verify(ca, never()).submitToCA(any());
    }

    @Test
    void caFailureIsReported() {
        when(requests.approveRequest("REQ-1", "officer")).thenReturn(request);
        request.setStatus("ISSUE_FAILED");
        when(ca.submitToCA(request)).thenReturn(request);
        var response = controller.approveRequest("REQ-1", user("officer"));
        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(response.getBody().isSuccess()).isFalse();
    }

    private static UserDetails user(String name) {
        return User.withUsername(name).password("").roles("RA_OFFICER").build();
    }
}
