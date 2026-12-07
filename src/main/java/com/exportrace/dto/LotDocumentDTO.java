package com.exportrace.dto;

import com.exportrace.entity.Document;

public class LotDocumentDTO {
    private String id;
    private String name;
    private String type;
    private String uploadedAt;
    private String uploadedBy;
    private String fileUrl;
    private String downloadUrl;
    private String size;
    private boolean required;
    private Integer version = 1;
    private String sha256;
    private Boolean active = true;
    private String mimeType;
    private boolean hasPhysicalFile;
    private String availabilityStatus; // AVAILABLE | UNAVAILABLE | UNCHECKED | STORAGE_UNAVAILABLE
    private String integrityStatus;    // VERIFIED | UNCHECKED | COMPROMISED | UNAVAILABLE | STORAGE_UNAVAILABLE
    private String documentStatus;     // ACTIVE | SUPERSEDED | ANNULLED
    private String annulledReason;
    private String annulledBy;
    private String annulledRole;
    private String annulledAt;
    private Long lockVersion;
    private boolean operationalDownloadAllowed;

    public LotDocumentDTO() {}

    public LotDocumentDTO(Document doc) {
        if (doc != null) {
            this.id = doc.getId() != null ? doc.getId().toString() : "";
            this.name = doc.getNombre();
            this.type = doc.getTipo();
            this.uploadedAt = doc.getFechaSubida() != null ? doc.getFechaSubida().toString() : "";
            this.uploadedBy = doc.getSubidoPor();
            this.fileUrl = doc.getUrl();
            this.version = doc.getVersion() != null ? doc.getVersion() : 1;
            this.sha256 = doc.getSha256();
            this.documentStatus = doc.getResolvedDocumentStatus();
            this.active = doc.isOperationalActive();
            this.annulledReason = doc.getAnnulledReason();
            this.annulledBy = doc.getAnnulledBy();
            this.annulledRole = doc.getAnnulledRole();
            this.annulledAt = doc.getAnnulledAt() != null ? doc.getAnnulledAt().toString() : null;
            this.lockVersion = doc.getLockVersion() != null ? doc.getLockVersion() : 0L;
            this.mimeType = doc.getMimeType();
            boolean hasPath = doc.getFilePath() != null && !doc.getFilePath().trim().isEmpty();
            boolean hasSize = doc.getFileSize() != null && doc.getFileSize() > 0;
            this.hasPhysicalFile = hasPath && hasSize;
            // Estado físico/integridad independiente del estado documental (ACTIVE/SUPERSEDED/ANNULLED)
            this.availabilityStatus = this.hasPhysicalFile ? "UNCHECKED" : "UNAVAILABLE";
            this.integrityStatus = !this.hasPhysicalFile
                    ? "UNAVAILABLE"
                    : (this.sha256 != null && !this.sha256.trim().isEmpty() ? "UNCHECKED" : "UNAVAILABLE");
            this.operationalDownloadAllowed = !doc.isAnnulled() && this.hasPhysicalFile;
            this.downloadUrl = (doc.getId() != null && this.operationalDownloadAllowed)
                    ? "/api/documents/" + doc.getId() + "/download"
                    : null;
            if (doc.getFileSize() != null && doc.getFileSize() > 0) {
                if (doc.getFileSize() < 1024 * 1024) {
                    this.size = String.format("%.1f KB", doc.getFileSize() / 1024.0);
                } else {
                    this.size = String.format("%.2f MB", doc.getFileSize() / (1024.0 * 1024.0));
                }
            } else {
                this.size = "Sin archivo";
            }
            this.required = "DECLARACION_JURADA".equalsIgnoreCase(doc.getTipo())
                    || "TICKET_PESAJE".equalsIgnoreCase(doc.getTipo());
        }
    }

    // Getters and Setters
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getUploadedAt() { return uploadedAt; }
    public void setUploadedAt(String uploadedAt) { this.uploadedAt = uploadedAt; }

    public String getUploadedBy() { return uploadedBy; }
    public void setUploadedBy(String uploadedBy) { this.uploadedBy = uploadedBy; }

    public String getFileUrl() { return fileUrl; }
    public void setFileUrl(String fileUrl) { this.fileUrl = fileUrl; }

    public String getDownloadUrl() { return downloadUrl; }
    public void setDownloadUrl(String downloadUrl) { this.downloadUrl = downloadUrl; }

    public String getSize() { return size; }
    public void setSize(String size) { this.size = size; }

    public boolean isRequired() { return required; }
    public void setRequired(boolean required) { this.required = required; }

    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }

    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }

    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }

    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }

    public boolean isHasPhysicalFile() { return hasPhysicalFile; }
    public void setHasPhysicalFile(boolean hasPhysicalFile) { this.hasPhysicalFile = hasPhysicalFile; }

    public String getAvailabilityStatus() { return availabilityStatus; }
    public void setAvailabilityStatus(String availabilityStatus) { this.availabilityStatus = availabilityStatus; }

    public String getIntegrityStatus() { return integrityStatus; }
    public void setIntegrityStatus(String integrityStatus) { this.integrityStatus = integrityStatus; }

    public String getDocumentStatus() { return documentStatus; }
    public void setDocumentStatus(String documentStatus) { this.documentStatus = documentStatus; }

    public String getAnnulledReason() { return annulledReason; }
    public void setAnnulledReason(String annulledReason) { this.annulledReason = annulledReason; }

    public String getAnnulledBy() { return annulledBy; }
    public void setAnnulledBy(String annulledBy) { this.annulledBy = annulledBy; }

    public String getAnnulledRole() { return annulledRole; }
    public void setAnnulledRole(String annulledRole) { this.annulledRole = annulledRole; }

    public String getAnnulledAt() { return annulledAt; }
    public void setAnnulledAt(String annulledAt) { this.annulledAt = annulledAt; }

    public Long getLockVersion() { return lockVersion; }
    public void setLockVersion(Long lockVersion) { this.lockVersion = lockVersion; }

    public boolean isOperationalDownloadAllowed() { return operationalDownloadAllowed; }
    public void setOperationalDownloadAllowed(boolean operationalDownloadAllowed) { this.operationalDownloadAllowed = operationalDownloadAllowed; }
}
