package com.exportrace.entity;

import com.exportrace.entity.enums.AttachmentVisibility;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.exportrace.entity.enums.SupportEntityType;
import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * Evidencia adjunta persistente para tickets del Centro de Soporte (Incidencias y Solicitudes de Servicio).
 * Modelo 1:N desacoplado que conserva el binario original en almacenamiento privado (Cloudflare R2 / local),
 * su integridad SHA-256, visibilidad (PUBLIC/INTERNAL) y el estado real de sincronización con Jira Service Management.
 */
@Entity
@Table(
    name = "support_attachments",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_support_att_entity_sha256",
            columnNames = {"entity_type", "entity_id", "sha256"}
        )
    },
    indexes = {
        @Index(name = "idx_support_att_entity", columnList = "entity_type, entity_id"),
        @Index(name = "idx_support_att_sync_retry", columnList = "sync_status, next_retry_at"),
        @Index(name = "idx_support_att_jira_key", columnList = "jira_issue_key")
    }
)
public class SupportAttachment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "entity_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private SupportEntityType entityType;

    @Column(name = "entity_id", nullable = false)
    private Long entityId;

    @Column(name = "original_name", nullable = false, length = 255)
    private String originalName;

    @Column(name = "stored_path", nullable = false, length = 500)
    private String storedPath;

    @Column(name = "mime_type", nullable = false, length = 100)
    private String mimeType;

    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "visibility", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private AttachmentVisibility visibility = AttachmentVisibility.PUBLIC;

    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private JiraSyncStatus syncStatus = JiraSyncStatus.PENDING;

    @Column(name = "sync_attempts", nullable = false)
    private Integer syncAttempts = 0;

    @Column(name = "next_retry_at")
    private LocalDateTime nextRetryAt;

    @Column(name = "last_sync_error", columnDefinition = "TEXT")
    private String lastSyncError;

    @Column(name = "jira_issue_key", length = 50)
    private String jiraIssueKey;

    @Column(name = "jira_temp_attachment_id", length = 100)
    private String jiraTempAttachmentId;

    @Column(name = "jira_attachment_id", length = 100)
    private String jiraAttachmentId;

    @Column(name = "jira_synced_at")
    private LocalDateTime jiraSyncedAt;

    @Column(name = "uploaded_by_user_id", nullable = false)
    private Long uploadedByUserId;

    @Column(name = "uploaded_by_email", nullable = false, length = 150)
    private String uploadedByEmail;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    @Column(name = "pii_purged", nullable = false)
    private Boolean piiPurged = Boolean.FALSE;

    @Column(name = "pii_purged_at")
    private LocalDateTime piiPurgedAt;

    @Column(name = "pii_purge_ticket", length = 50)
    private String piiPurgeTicket;

    @Version
    @Column(name = "version")
    private Long version = 0L;

    public SupportAttachment() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
        this.visibility = AttachmentVisibility.PUBLIC;
        this.syncStatus = JiraSyncStatus.PENDING;
        this.syncAttempts = 0;
        this.piiPurged = Boolean.FALSE;
    }

    @PrePersist
    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        if (this.createdAt == null) this.createdAt = now;
        if (this.updatedAt == null) this.updatedAt = now;
        if (this.visibility == null) this.visibility = AttachmentVisibility.PUBLIC;
        if (this.syncStatus == null) this.syncStatus = JiraSyncStatus.PENDING;
        if (this.syncAttempts == null) this.syncAttempts = 0;
        if (this.piiPurged == null) this.piiPurged = Boolean.FALSE;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public SupportEntityType getEntityType() { return entityType; }
    public void setEntityType(SupportEntityType entityType) { this.entityType = entityType; }

    public Long getEntityId() { return entityId; }
    public void setEntityId(Long entityId) { this.entityId = entityId; }

    public String getOriginalName() { return originalName; }
    public void setOriginalName(String originalName) { this.originalName = originalName; }

    public String getStoredPath() { return storedPath; }
    public void setStoredPath(String storedPath) { this.storedPath = storedPath; }

    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }

    public Long getFileSize() { return fileSize; }
    public void setFileSize(Long fileSize) { this.fileSize = fileSize; }

    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }

    public AttachmentVisibility getVisibility() { return visibility; }
    public void setVisibility(AttachmentVisibility visibility) { this.visibility = visibility; }

    public JiraSyncStatus getSyncStatus() { return syncStatus; }
    public void setSyncStatus(JiraSyncStatus syncStatus) { this.syncStatus = syncStatus; }

    public Integer getSyncAttempts() { return syncAttempts; }
    public void setSyncAttempts(Integer syncAttempts) { this.syncAttempts = syncAttempts; }

    public LocalDateTime getNextRetryAt() { return nextRetryAt; }
    public void setNextRetryAt(LocalDateTime nextRetryAt) { this.nextRetryAt = nextRetryAt; }

    public String getLastSyncError() { return lastSyncError; }
    public void setLastSyncError(String lastSyncError) { this.lastSyncError = lastSyncError; }

    public String getJiraIssueKey() { return jiraIssueKey; }
    public void setJiraIssueKey(String jiraIssueKey) { this.jiraIssueKey = jiraIssueKey; }

    public String getJiraTempAttachmentId() { return jiraTempAttachmentId; }
    public void setJiraTempAttachmentId(String jiraTempAttachmentId) { this.jiraTempAttachmentId = jiraTempAttachmentId; }

    public String getJiraAttachmentId() { return jiraAttachmentId; }
    public void setJiraAttachmentId(String jiraAttachmentId) { this.jiraAttachmentId = jiraAttachmentId; }

    public LocalDateTime getJiraSyncedAt() { return jiraSyncedAt; }
    public void setJiraSyncedAt(LocalDateTime jiraSyncedAt) { this.jiraSyncedAt = jiraSyncedAt; }

    public Long getUploadedByUserId() { return uploadedByUserId; }
    public void setUploadedByUserId(Long uploadedByUserId) { this.uploadedByUserId = uploadedByUserId; }

    public String getUploadedByEmail() { return uploadedByEmail; }
    public void setUploadedByEmail(String uploadedByEmail) { this.uploadedByEmail = uploadedByEmail; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public Boolean getPiiPurged() { return piiPurged; }
    public void setPiiPurged(Boolean piiPurged) { this.piiPurged = piiPurged; }

    public LocalDateTime getPiiPurgedAt() { return piiPurgedAt; }
    public void setPiiPurgedAt(LocalDateTime piiPurgedAt) { this.piiPurgedAt = piiPurgedAt; }

    public String getPiiPurgeTicket() { return piiPurgeTicket; }
    public void setPiiPurgeTicket(String piiPurgeTicket) { this.piiPurgeTicket = piiPurgeTicket; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
}
