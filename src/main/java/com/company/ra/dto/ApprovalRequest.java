package com.company.ra.dto;

import jakarta.validation.constraints.Size;

/**
 * Request DTO for approving a certificate request
 */
public record ApprovalRequest(@Size(max = 1000) String comments) {
}
