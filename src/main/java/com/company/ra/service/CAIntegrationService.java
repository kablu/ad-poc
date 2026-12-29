package com.company.ra.service;

import com.company.ra.entity.CertificateRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Issues and revokes certificates through the EJBCA REST API.
 *
 * The EJBCA certificate profile used here must not have an approval profile: EJBCA rejects
 * pkcs10enroll in that case. Approval happens in this application, before submitToCA is called.
 */
@Service
public class CAIntegrationService {

    private static final Logger logger = LoggerFactory.getLogger(CAIntegrationService.class);

    /** RFC 5280 reasons an RA may use, by their EJBCA names. */
    public static final Set<String> REVOCATION_REASONS = Set.of(
        "UNSPECIFIED", "KEY_COMPROMISE", "AFFILIATION_CHANGED", "SUPERSEDED",
        "CESSATION_OF_OPERATION", "PRIVILEGES_WITHDRAWN");

    private final RestTemplate restTemplate;
    private final CertificateRequestService certificateRequestService;
    private final String baseUrl;
    private final String caName;
    private final String certificateProfile;
    private final String endEntityProfile;

    public CAIntegrationService(RestTemplate ejbcaRestTemplate,
                                CertificateRequestService certificateRequestService,
                                @Value("${ejbca.base-url}") String baseUrl,
                                @Value("${ejbca.ca-name}") String caName,
                                @Value("${ejbca.certificate-profile}") String certificateProfile,
                                @Value("${ejbca.end-entity-profile}") String endEntityProfile) {
        this.restTemplate = ejbcaRestTemplate;
        this.certificateRequestService = certificateRequestService;
        this.baseUrl = baseUrl;
        this.caName = caName;
        this.certificateProfile = certificateProfile;
        this.endEntityProfile = endEntityProfile;
    }

    /**
     * Send an APPROVED request to EJBCA. The request becomes ISSUED, or ISSUE_FAILED if EJBCA
     * refuses it or cannot be reached; a failed request can be retried.
     *
     * @return the updated request
     */
    public CertificateRequest submitToCA(CertificateRequest certRequest) {
        String requestId = certRequest.getRequestId();
        try {
            byte[] enrollmentCode = new byte[24];
            new SecureRandom().nextBytes(enrollmentCode);

            Map<String, Object> payload = new HashMap<>();
            payload.put("certificate_request", certRequest.getCsrPem());
            payload.put("certificate_authority_name", caName);
            payload.put("certificate_profile_name", certificateProfile);
            payload.put("end_entity_profile_name", endEntityProfile);
            // One EJBCA end entity per AD user: EJBCA does not let two end entities share a subject DN,
            // so a name per request would block every renewal.
            payload.put("username", certRequest.getUsername());
            payload.put("password", Base64.getUrlEncoder().encodeToString(enrollmentCode));
            payload.put("include_chain", false);

            Map<?, ?> body = restTemplate.postForObject(
                URI.create(baseUrl + "/certificate/pkcs10enroll"), payload, Map.class);
            if (body == null || !(body.get("certificate") instanceof String encoded)) {
                throw new IllegalStateException("EJBCA response has no certificate");
            }

            byte[] der = Base64.getDecoder().decode(encoded);
            X509Certificate certificate = parse(der);
            String serial = certificate.getSerialNumber().toString(16).toUpperCase();
            logger.info("EJBCA issued certificate {} for request {}", serial, requestId);
            return certificateRequestService.markAsIssued(requestId, serial, toPem(der));

        } catch (RestClientResponseException e) {
            logger.error("EJBCA refused request {}: {} {}", requestId, e.getStatusCode(), e.getResponseBodyAsString());
        } catch (Exception e) {
            logger.error("Could not issue a certificate for request {}", requestId, e);
        }
        return certificateRequestService.markAsIssueFailed(requestId);
    }

    /**
     * Revoke an issued certificate in EJBCA.
     *
     * @param certRequest request holding the issued certificate
     * @param reason one of {@link #REVOCATION_REASONS}
     * @return true if EJBCA revoked the certificate
     */
    public boolean revokeCertificate(CertificateRequest certRequest, String reason) {
        String serial = certRequest.getCertificateSerialNumber();
        try {
            String issuer = parse(certRequest.getCertificatePem().getBytes(StandardCharsets.US_ASCII))
                .getIssuerX500Principal().getName();
            URI uri = UriComponentsBuilder.fromUriString(baseUrl)
                .pathSegment("certificate", issuer, serial, "revoke")
                .queryParam("reason", reason)
                .encode().build().toUri();
            restTemplate.put(uri, null);
            logger.info("EJBCA revoked certificate {}, reason {}", serial, reason);
            return true;
        } catch (RestClientResponseException e) {
            logger.error("EJBCA refused to revoke {}: {} {}", serial, e.getStatusCode(), e.getResponseBodyAsString());
        } catch (Exception e) {
            logger.error("Could not revoke certificate {}", serial, e);
        }
        return false;
    }

    private static X509Certificate parse(byte[] encoded) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(encoded));
    }

    private static String toPem(byte[] der) {
        return "-----BEGIN CERTIFICATE-----\n"
            + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der)
            + "\n-----END CERTIFICATE-----\n";
    }
}
