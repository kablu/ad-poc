package com.company.ra.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request DTO for rejecting a certificate request
 */
public record RejectionRequest(
        @NotBlank(message = "Rejection reason is required") @Size(max = 500) String reason) {
}
