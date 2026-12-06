package com.exportrace.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class CancelLotRequest {

    @NotBlank(message = "El motivo de anulación es obligatorio.")
    @Size(min = 15, max = 500, message = "El motivo de anulación debe tener entre 15 y 500 caracteres.")
    private String reason;

    private Long version;

    public CancelLotRequest() {}

    public CancelLotRequest(String reason, Long version) {
        this.reason = reason;
        this.version = version;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }
}
