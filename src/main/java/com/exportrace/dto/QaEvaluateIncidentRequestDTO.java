package com.exportrace.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Solicitud de evaluación explícita por QA autorizado sobre una incidencia térmica subsanada o rectificada (OBS-RC4-02).
 */
public class QaEvaluateIncidentRequestDTO {

    @NotBlank(message = "El dictamen QA es obligatorio (FAVORABLE o DESFAVORABLE).")
    private String disposition; // FAVORABLE | DESFAVORABLE

    @NotBlank(message = "El sustento técnico de evaluación QA es obligatorio.")
    @Size(min = 15, message = "El sustento de evaluación QA debe contener al menos 15 caracteres descriptivos.")
    private String evaluationNotes;

    /**
     * Opcional: si disposition == DESFAVORABLE y rejectLot == true, rechaza definitivamente el lote vía máquina de estados.
     */
    private Boolean rejectLot = false;

    public QaEvaluateIncidentRequestDTO() {}

    public QaEvaluateIncidentRequestDTO(String disposition, String evaluationNotes, Boolean rejectLot) {
        this.disposition = disposition;
        this.evaluationNotes = evaluationNotes;
        this.rejectLot = rejectLot;
    }

    public String getDisposition() { return disposition; }
    public void setDisposition(String disposition) { this.disposition = disposition; }

    public String getEvaluationNotes() { return evaluationNotes; }
    public void setEvaluationNotes(String evaluationNotes) { this.evaluationNotes = evaluationNotes; }

    public Boolean getRejectLot() { return rejectLot; }
    public void setRejectLot(Boolean rejectLot) { this.rejectLot = rejectLot; }
}
