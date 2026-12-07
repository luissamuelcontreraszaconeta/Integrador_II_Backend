package com.exportrace.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Solicitud de edición restringida de metadatos documentales que no comprometen
 * la trazabilidad criptográfica ni sanitaria (solo etiqueta/nombre visible .pdf).
 */
public class UpdateDocumentMetadataRequestDTO {

    @NotBlank(message = "El nombre descriptivo del documento es obligatorio.")
    @Size(min = 5, max = 180, message = "El nombre del documento debe tener entre 5 y 180 caracteres.")
    private String name;

    @NotBlank(message = "El motivo de edición es obligatorio.")
    @Size(min = 15, max = 500, message = "El motivo de edición debe tener entre 15 y 500 caracteres descriptivos.")
    private String reason;

    private Long expectedLockVersion;

    public UpdateDocumentMetadataRequestDTO() {}

    public UpdateDocumentMetadataRequestDTO(String name, String reason, Long expectedLockVersion) {
        this.name = name;
        this.reason = reason;
        this.expectedLockVersion = expectedLockVersion;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public Long getExpectedLockVersion() { return expectedLockVersion; }
    public void setExpectedLockVersion(Long expectedLockVersion) { this.expectedLockVersion = expectedLockVersion; }
}
