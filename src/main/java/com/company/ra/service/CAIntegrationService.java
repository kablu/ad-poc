package com.company.ra.service;

import com.company.ra.entity.CertificateRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Service for integrating with the Certificate Authority (EJBCA REST API)
 */
@Service
public class CAIntegrationService {

    private static final Logger logger = LoggerFactory.getLogger(CAIntegrationService.class);

    /** Reasons accepted by EJBCA, without the ones that would lift a revocation. */
    private static final Set<String> REVOCATION_REASONS = Set.of(
        "UNSPECIFIED", "KEY_COMPROMISE", "CA_COMPROMISE", "AFFILIATION_CHANGED", "SUPERSEDED",
        "CESSATION_OF_OPERATION", "CERTIFICATE_HOLD", "PRIVILEGES_WITHDRAWN", "AA_COMPROMISE");

    private final RestTemplate restTemplate;
    private final CertificateRequestService certificateRequestService;
    private final SecureRandom random = new SecureRandom();

    @Value("${ca.ejbca.baseUrl}")
    private String baseUrl;

    @Value("${ca.ejbca.caName}")
    private String caName;

    @Value("${ca.ejbca.issuerDn}")
    private String issuerDn;

    @Value("${ca.ejbca.endEntityProfile}")
    private String endEntityProfile;

    @Value("${ca.ejbca.certificateProfilePrefix}")
    private String certificateProfilePrefix;

    public CAIntegrationService(@Lazy RestTemplate ejbcaRestTemplate,
                                CertificateRequestService certificateRequestService) {
        this.restTemplate = ejbcaRestTemplate;
        this.certificateRequestService = certificateRequestService;
    }

    /**
     * Submit CSR to CA for certificate issuance
     *
     * @param certRequest Certificate request
     * @return true if the certificate was issued
     */
    public boolean submitToCA(CertificateRequest certRequest) {
        try {
            logger.info("Submitting certificate request to CA: {}", certRequest.getRequestId());

            byte[] enrollmentCode = new byte[24];
            random.nextBytes(enrollmentCode);

            Map<String, Object> payload = Map.of(
                "certificate_request", certRequest.getCsrPem(),
                "certificate_authority_name", caName,
                "end_entity_profile_name", endEntityProfile,
                "certificate_profile_name",
                    certificateProfilePrefix + certRequest.getCertificateType().toUpperCase(Locale.ROOT),
                // EJBCA ties a subject DN to one username, so this must not vary per request
                "username", certRequest.getUsername(),
                "password", HexFormat.of().formatHex(enrollmentCode),
                "include_chain", false);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            Map<?, ?> response = restTemplate.postForObject(
                baseUrl + "/certificate/pkcs10enroll", new HttpEntity<>(payload, headers), Map.class);

            if (response == null || !(response.get("serial_number") instanceof String serialNumber)
                    || !(response.get("certificate") instanceof String certificate)) {
                logger.error("CA response is missing certificate data for request: {}", certRequest.getRequestId());
                return false;
            }

            certificateRequestService.markAsIssued(certRequest.getRequestId(), serialNumber, toPem(certificate));
            logger.info("Certificate issued by CA: {}, serial: {}", certRequest.getRequestId(), serialNumber);
            return true;

        } catch (Exception e) {
            logger.error("Failed to submit certificate request to CA: {}", certRequest.getRequestId(), e);
            return false;
        }
    }

    /**
     * Retrieve an issued certificate. It is stored with the request at issuance.
     *
     * @param requestId Certificate request ID
     * @return Certificate in PEM format or null
     */
    public String retrieveCertificate(String requestId) {
        CertificateRequest certRequest = certificateRequestService.getRequest(requestId);
        return certRequest == null ? null : certRequest.getCertificatePem();
    }

    /**
     * Revoke certificate at CA
     *
     * @param serialNumber Certificate serial number (hex)
     * @param reason Revocation reason, e.g. KEY_COMPROMISE or keyCompromise
     * @param revokedBy Username who initiated revocation
     * @return true if revocation successful
     */
    public boolean revokeCertificate(String serialNumber, String reason, String revokedBy) {
        try {
            String ejbcaReason = toEjbcaReason(reason);
            logger.info("Revoking certificate at CA: {}, reason: {}, by: {}", serialNumber, ejbcaReason, revokedBy);

            restTemplate.exchange(baseUrl + "/certificate/{issuer}/{serial}/revoke?reason={reason}",
                HttpMethod.PUT, HttpEntity.EMPTY, Map.class, issuerDn, serialNumber, ejbcaReason);

            logger.info("Certificate revoked successfully at CA: {}", serialNumber);
            return true;

        } catch (Exception e) {
            logger.error("Failed to revoke certificate at CA: {}", serialNumber, e);
            return false;
        }
    }

    /**
     * Check certificate status at CA
     *
     * @param serialNumber Certificate serial number (hex)
     * @return VALID, REVOKED, or null if the status could not be determined
     */
    public String checkCertificateStatus(String serialNumber) {
        try {
            Map<?, ?> response = restTemplate.getForObject(
                baseUrl + "/certificate/{issuer}/{serial}/revocationstatus", Map.class, issuerDn, serialNumber);
            if (response == null || !(response.get("revoked") instanceof Boolean revoked)) {
                return null;
            }
            return revoked ? "REVOKED" : "VALID";

        } catch (Exception e) {
            logger.error("Error checking certificate status at CA: {}", serialNumber, e);
            return null;
        }
    }

    static String toEjbcaReason(String reason) {
        if (reason == null) {
            return "UNSPECIFIED";
        }
        String normalized = reason.trim()
            .replaceAll("([a-z])([A-Z])", "$1_$2")
            .replaceAll("[\\s-]+", "_")
            .toUpperCase(Locale.ROOT);
        if (!REVOCATION_REASONS.contains(normalized)) {
            logger.warn("Unknown revocation reason '{}', using UNSPECIFIED", reason);
            return "UNSPECIFIED";
        }
        return normalized;
    }

    private static String toPem(String base64Der) {
        byte[] der = Base64.getMimeDecoder().decode(base64Der);
        return "-----BEGIN CERTIFICATE-----\n"
            + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
            + "\n-----END CERTIFICATE-----\n";
    }
}
