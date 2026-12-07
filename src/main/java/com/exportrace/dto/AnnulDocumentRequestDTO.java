package com.exportrace.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Solicitud de anulación lógica documental (OBS-RC4-01 / Bloque A2).
 */
public class AnnulDocumentRequestDTO {

    @NotBlank(message = "El motivo de anulación es obligatorio.")
    @Size(min = 15, max = 500, message = "El motivo de anulación debe tener entre 15 y 500 caracteres descriptivos.")
    private String reason;

    /**
     * Versión optimista esperada del documento (opcional para control de concurrencia desde UI).
     */
    private Long expectedLockVersion;

    public AnnulDocumentRequestDTO() {}

    public AnnulDocumentRequestDTO(String reason) {
        this.reason = reason;
    }

    public AnnulDocumentRequestDTO(String reason, Long expectedLockVersion) {
        this.reason = reason;
        this.expectedLockVersion = expectedLockVersion;
    }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public Long getExpectedLockVersion() { return expectedLockVersion; }
    public void setExpectedLockVersion(Long expectedLockVersion) { this.expectedLockVersion = expectedLockVersion; }
}
