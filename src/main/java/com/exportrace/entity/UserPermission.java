package com.exportrace.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * Asignación granular individual de permisos RBAC por usuario (RC.4 — Separación de Funciones).
 * Permite delegar permisos sensibles (p. ej. DOCUMENT_ANNUL o COLD_CHAIN_QA_EVALUATE)
 * exclusivamente a responsables autorizados sin concederlos globalmente a todo un rol operativo.
 */
@Entity
@Table(name = "user_permissions", uniqueConstraints = {
        @UniqueConstraint(columnNames = {"user_id", "permission_id"})
})
public class UserPermission {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "permission_id", nullable = false)
    private Permission permission;

    @Column(name = "granted_by", length = 150)
    private String grantedBy;

    @Column(name = "reason", length = 300)
    private String reason;

    @Column(name = "activo", nullable = false)
    private Boolean activo = true;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public UserPermission() {}

    public UserPermission(User user, Permission permission, String grantedBy, String reason) {
        this.user = user;
        this.permission = permission;
        this.grantedBy = grantedBy;
        this.reason = reason;
        this.activo = true;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }

    public Permission getPermission() { return permission; }
    public void setPermission(Permission permission) { this.permission = permission; }

    public String getGrantedBy() { return grantedBy; }
    public void setGrantedBy(String grantedBy) { this.grantedBy = grantedBy; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public Boolean getActivo() { return activo; }
    public void setActivo(Boolean activo) { this.activo = activo; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
