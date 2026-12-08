package com.exportrace.dto;

import com.exportrace.entity.SupportAttachment;
import com.exportrace.entity.enums.AttachmentVisibility;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.exportrace.entity.enums.SupportEntityType;

import java.time.LocalDateTime;

/**
 * DTO de salida seguro para evidencias del Centro de Soporte.
 * Nunca expone storedPath físico de R2/disco ni credenciales/tokens de Jira.
 */
public class SupportAttachmentDTO {

    private Long id;
    private String entityType;
    private Long entityId;
    private String originalName;
    private String mimeType;
    private Long fileSize;
    private String sha256;
    private String visibility;
    private String syncStatus;
    private String syncStatusLabel;
    private Integer syncAttempts;
    private String jiraIssueKey;
    private String jiraAttachmentId;
    private LocalDateTime jiraSyncedAt;
    private String uploadedByEmail;
    private LocalDateTime createdAt;
    private boolean piiPurged;
    private String downloadUrl;
    private String syncDetail;

    public SupportAttachmentDTO() {}

    public SupportAttachmentDTO(SupportAttachment entity) {
        this.id = entity.getId();
        this.entityType = entity.getEntityType() != null ? entity.getEntityType().name() : null;
        this.entityId = entity.getEntityId();
        this.originalName = entity.getOriginalName();
        this.mimeType = entity.getMimeType();
        this.fileSize = entity.getFileSize();
        this.sha256 = entity.getSha256();
        this.visibility = entity.getVisibility() != null
                ? entity.getVisibility().name()
                : AttachmentVisibility.PUBLIC.name();
        JiraSyncStatus status = entity.getSyncStatus() != null ? entity.getSyncStatus() : JiraSyncStatus.PENDING;
        this.syncStatus = status.name();
        this.syncStatusLabel = resolveSyncLabel(status);
        this.syncAttempts = entity.getSyncAttempts() != null ? entity.getSyncAttempts() : 0;
        this.jiraIssueKey = entity.getJiraIssueKey();
        this.jiraAttachmentId = entity.getJiraAttachmentId();
        this.jiraSyncedAt = entity.getJiraSyncedAt();
        this.uploadedByEmail = entity.getUploadedByEmail();
        this.createdAt = entity.getCreatedAt();
        this.piiPurged = Boolean.TRUE.equals(entity.getPiiPurged());
        if (!this.piiPurged && entity.getId() != null && entity.getEntityId() != null) {
            String base = entity.getEntityType() == SupportEntityType.SERVICE_REQUEST
                    ? "/api/service-requests/"
                    : "/api/incidents/";
            this.downloadUrl = base + entity.getEntityId() + "/attachments/" + entity.getId() + "/download";
        }
        if (status == JiraSyncStatus.RETRY_PENDING || status == JiraSyncStatus.ERROR) {
            this.syncDetail = entity.getLastSyncError();
        }
    }

    private static String resolveSyncLabel(JiraSyncStatus status) {
        return switch (status) {
            case SYNCED -> "Sincronizada con Jira";
            case RETRY_PENDING -> "Pendiente de reintento";
            case ERROR -> "Error de sincronización";
            case PENDING -> "Pendiente de envío a Jira";
        };
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getEntityType() { return entityType; }
    public void setEntityType(String entityType) { this.entityType = entityType; }

    public Long getEntityId() { return entityId; }
    public void setEntityId(Long entityId) { this.entityId = entityId; }

    public String getOriginalName() { return originalName; }
    public void setOriginalName(String originalName) { this.originalName = originalName; }

    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }

    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }

    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }

    public String getVisibility() { return visibility; }
    public void setVisibility(String visibility) { this.visibility = visibility; }

    public String getSyncStatus() { return syncStatus; }
    public void setSyncStatus(String syncStatus) { this.syncStatus = syncStatus; }

    public String getSyncStatusLabel() { return syncStatusLabel; }
    public void setSyncStatusLabel(String syncStatusLabel) { this.syncStatusLabel = syncStatusLabel; }

    public Integer getSyncAttempts() { return syncAttempts; }
    public void setSyncAttempts(Integer syncAttempts) { this.syncAttempts = syncAttempts; }

    public String getJiraIssueKey() { return jiraIssueKey; }
    public void setJiraIssueKey(String jiraIssueKey) { this.jiraIssueKey = jiraIssueKey; }

    public String getJiraAttachmentId() { return jiraAttachmentId; }
    public void setJiraAttachmentId(String jiraAttachmentId) { this.jiraAttachmentId = jiraAttachmentId; }

    public LocalDateTime getJiraSyncedAt() { return jiraSyncedAt; }
    public void setJiraSyncedAt(LocalDateTime jiraSyncedAt) { this.jiraSyncedAt = jiraSyncedAt; }

    public String getUploadedByEmail() { return uploadedByEmail; }
    public void setUploadedByEmail(String uploadedByEmail) { this.uploadedByEmail = uploadedByEmail; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public boolean isPiiPurged() { return piiPurged; }
    public void setPiiPurged(boolean piiPurged) { this.piiPurged = piiPurged; }

    public String getDownloadUrl() { return downloadUrl; }
    public void setDownloadUrl(String downloadUrl) { this.downloadUrl = downloadUrl; }

    public String getSyncDetail() { return syncDetail; }
    public void setSyncDetail(String syncDetail) { this.syncDetail = syncDetail; }
}
