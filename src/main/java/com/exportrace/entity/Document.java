package com.exportrace.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "documents", uniqueConstraints = {
        @UniqueConstraint(name = "uk_lot_doc_type_version", columnNames = {"lote_id", "tipo", "version"})
})
public class Document {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String nombre;

    @Column(nullable = false)
    private String tipo; // DECLARACION_JURADA, CERTIFICADO_ORIGEN, REGISTRO_SANITARIO, INFORME_ENSAYO, etc.

    @Column(nullable = false)
    private String url;

    @Column(name = "fecha_subida", nullable = false)
    private LocalDateTime fechaSubida;

    @Column(name = "subido_por")
    private String subidoPor;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lote_id", nullable = false)
    private Lot lote;

    @Column(name = "version", nullable = false)
    private Integer version = 1;

    @Column(name = "sha256", length = 64)
    private String sha256;

    @Column(name = "mime_type")
    private String mimeType = "application/pdf";

    @Column(name = "file_size")
    private Long fileSize = 0L;

    @Column(name = "active", nullable = false)
    private Boolean active = true;

    @Column(name = "file_path")
    private String filePath;

    // OBS-RC4-01 (Bloque A2): Ciclo de vida documental explícito y trazabilidad de anulación lógica
    @Column(name = "document_status", nullable = false, length = 24)
    private String documentStatus = "ACTIVE"; // ACTIVE | SUPERSEDED | ANNULLED

    @Column(name = "annulled_reason", length = 500)
    private String annulledReason;

    @Column(name = "annulled_by", length = 150)
    private String annulledBy;

    @Column(name = "annulled_role", length = 60)
    private String annulledRole;

    @Column(name = "annulled_at")
    private LocalDateTime annulledAt;

    @Version
    @Column(name = "lock_version", nullable = false)
    private Long lockVersion = 0L;

    public Document() {
        this.fechaSubida = LocalDateTime.now();
        this.version = 1;
        this.active = true;
        this.documentStatus = "ACTIVE";
        this.lockVersion = 0L;
        this.mimeType = "application/pdf";
    }

    public Document(String nombre, String tipo, String url, String subidoPor, Lot lote) {
        this.nombre = nombre;
        this.tipo = tipo;
        this.url = url;
        this.subidoPor = subidoPor;
        this.lote = lote;
        this.fechaSubida = LocalDateTime.now();
        this.version = 1;
        this.active = true;
        this.documentStatus = "ACTIVE";
        this.lockVersion = 0L;
        this.mimeType = "application/pdf";
    }

    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getNombre() { return nombre; }
    public void setNombre(String nombre) { this.nombre = nombre; }

    public String getTipo() { return tipo; }
    public void setTipo(String tipo) { this.tipo = tipo; }

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public LocalDateTime getFechaSubida() { return fechaSubida; }
    public void setFechaSubida(LocalDateTime fechaSubida) { this.fechaSubida = fechaSubida; }

    public String getSubidoPor() { return subidoPor; }
    public void setSubidoPor(String subidoPor) { this.subidoPor = subidoPor; }

    public Lot getLote() { return lote; }
    public void setLote(Lot lote) { this.lote = lote; }

    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }

    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }

    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }

    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }

    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }

    public String getFilePath() { return filePath; }
    public void setFilePath(String filePath) { this.filePath = filePath; }

    public String getDocumentStatus() { return documentStatus; }
    public void setDocumentStatus(String documentStatus) { this.documentStatus = documentStatus; }

    public String getAnnulledReason() { return annulledReason; }
    public void setAnnulledReason(String annulledReason) { this.annulledReason = annulledReason; }

    public String getAnnulledBy() { return annulledBy; }
    public void setAnnulledBy(String annulledBy) { this.annulledBy = annulledBy; }

    public String getAnnulledRole() { return annulledRole; }
    public void setAnnulledRole(String annulledRole) { this.annulledRole = annulledRole; }

    public LocalDateTime getAnnulledAt() { return annulledAt; }
    public void setAnnulledAt(LocalDateTime annulledAt) { this.annulledAt = annulledAt; }

    public Long getLockVersion() { return lockVersion; }
    public void setLockVersion(Long lockVersion) { this.lockVersion = lockVersion; }

    @Transient
    public String getResolvedDocumentStatus() {
        if ("ANNULLED".equalsIgnoreCase(this.documentStatus)) {
            return "ANNULLED";
        }
        if ("SUPERSEDED".equalsIgnoreCase(this.documentStatus) || Boolean.FALSE.equals(this.active)) {
            return "SUPERSEDED";
        }
        return "ACTIVE";
    }

    @Transient
    public boolean isAnnulled() {
        return "ANNULLED".equalsIgnoreCase(getResolvedDocumentStatus());
    }

    @Transient
    public boolean isOperationalActive() {
        return !Boolean.FALSE.equals(this.active) && "ACTIVE".equalsIgnoreCase(getResolvedDocumentStatus());
    }
}
