package com.exportrace.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "cold_chain_records")
public class ColdChainRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lote_id", nullable = false)
    private Lot lote;

    @Column(name = "fecha_hora", nullable = false)
    private LocalDateTime fechaHora;

    @Column(name = "temperatura_celsius", nullable = false)
    private Double temperaturaCelsius;

    @Column(name = "ubicacion_camara")
    private String ubicacionCamara;

    @Column(name = "responsable_nombre")
    private String responsableNombre;

    @Column(name = "estado_medicion", nullable = false)
    private String estadoMedicion; // NORMAL, WARNING, CRITICAL

    @Column(columnDefinition = "TEXT")
    private String observaciones;

    // OBS-RC4-02: Rectificación auditable de error de digitación (la lectura original permanece INMUTABLE)
    @Column(name = "rectified_as_data_entry_error")
    private Boolean rectifiedAsDataEntryError = false;

    @Column(name = "rectified_temperature")
    private Double rectifiedTemperature;

    @Column(name = "rectification_reason", columnDefinition = "TEXT")
    private String rectificationReason;

    @Column(name = "rectified_by")
    private String rectifiedBy;

    @Column(name = "rectified_at")
    private LocalDateTime rectifiedAt;

    public ColdChainRecord() {
        this.fechaHora = LocalDateTime.now();
        this.estadoMedicion = "NORMAL";
        this.rectifiedAsDataEntryError = false;
    }

    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Lot getLote() { return lote; }
    public void setLote(Lot lote) { this.lote = lote; }

    public LocalDateTime getFechaHora() { return fechaHora; }
    public void setFechaHora(LocalDateTime fechaHora) { this.fechaHora = fechaHora; }

    public Double getTemperaturaCelsius() { return temperaturaCelsius; }
    public void setTemperaturaCelsius(Double temperaturaCelsius) { this.temperaturaCelsius = temperaturaCelsius; }

    public String getUbicacionCamara() { return ubicacionCamara; }
    public void setUbicacionCamara(String ubicacionCamara) { this.ubicacionCamara = ubicacionCamara; }

    public String getResponsableNombre() { return responsableNombre; }
    public void setResponsableNombre(String responsableNombre) { this.responsableNombre = responsableNombre; }

    public String getEstadoMedicion() { return estadoMedicion; }
    public void setEstadoMedicion(String estadoMedicion) { this.estadoMedicion = estadoMedicion; }

    public String getObservaciones() { return observaciones; }
    public void setObservaciones(String observaciones) { this.observaciones = observaciones; }

    public Boolean getRectifiedAsDataEntryError() { return rectifiedAsDataEntryError; }
    public void setRectifiedAsDataEntryError(Boolean rectifiedAsDataEntryError) { this.rectifiedAsDataEntryError = rectifiedAsDataEntryError; }

    public Double getRectifiedTemperature() { return rectifiedTemperature; }
    public void setRectifiedTemperature(Double rectifiedTemperature) { this.rectifiedTemperature = rectifiedTemperature; }

    public String getRectificationReason() { return rectificationReason; }
    public void setRectificationReason(String rectificationReason) { this.rectificationReason = rectificationReason; }

    public String getRectifiedBy() { return rectifiedBy; }
    public void setRectifiedBy(String rectifiedBy) { this.rectifiedBy = rectifiedBy; }

    public LocalDateTime getRectifiedAt() { return rectifiedAt; }
    public void setRectifiedAt(LocalDateTime rectifiedAt) { this.rectifiedAt = rectifiedAt; }
}
