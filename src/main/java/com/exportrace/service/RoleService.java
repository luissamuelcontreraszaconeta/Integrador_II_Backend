package com.exportrace.service;

import com.exportrace.dto.RoleDTO;
import com.exportrace.entity.Permission;
import com.exportrace.entity.Role;
import com.exportrace.entity.User;
import com.exportrace.repository.PermissionRepository;
import com.exportrace.repository.RoleRepository;
import com.exportrace.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class RoleService {

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private AuditService auditService;

    @Autowired
    private SessionService sessionService;

    public List<RoleDTO> getAllRoles() {
        return roleRepository.findAll().stream().map(role -> {
            long count = userRepository.countByRoleId(role.getId());
            return new RoleDTO(role, count);
        }).collect(Collectors.toList());
    }

    public RoleDTO getRoleById(Long id) {
        Role role = roleRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Rol no encontrado con ID: " + id));
        long count = userRepository.countByRoleId(role.getId());
        return new RoleDTO(role, count);
    }

    @Transactional
    public RoleDTO updateRolePermissions(Long roleId, List<String> permissionCodes,
                                         String adminEmail, HttpServletRequest request) {
        Role role = roleRepository.findById(roleId)
                .orElseThrow(() -> new RuntimeException("Rol no encontrado con ID: " + roleId));

        User admin = userRepository.findByEmail(adminEmail).orElse(null);
        Long adminId = admin != null ? admin.getId() : null;
        String adminName = admin != null ? admin.getNombre() : "ADMIN";
        String adminRole = admin != null && admin.getRole() != null ? admin.getRole().getNombre() : "ADMINISTRADOR";
        boolean actorIsSuperAdmin = "SUPERADMIN".equalsIgnoreCase(adminRole);

        // BR-01: ADMINISTRADOR no puede modificar el rol SUPERADMIN
        if (!actorIsSuperAdmin && "SUPERADMIN".equalsIgnoreCase(role.getNombre())) {
            auditService.logAction(
                    adminId, adminName, adminRole,
                    "PRIVILEGE_ESCALATION_BLOCKED", "SEGURIDAD", "Role", String.valueOf(role.getId()),
                    "Intento bloqueado de modificar permisos del rol SUPERADMIN por actor " + adminRole,
                    null, null, "DENEGADO", request
            );
            throw new org.springframework.security.access.AccessDeniedException(
                    "Acceso denegado: El rol ADMINISTRADOR no está autorizado para modificar el rol SUPERADMIN."
            );
        }

        // BR-01: Verificar códigos reservados o fuera del alcance del actor (anti-escalamiento de privilegios)
        Set<String> actorAllowedCodes = (admin != null && admin.getRole() != null && admin.getRole().getPermissions() != null)
                ? admin.getRole().getPermissions().stream()
                    .filter(p -> Boolean.TRUE.equals(p.getActivo()))
                    .map(Permission::getCodigo)
                    .collect(Collectors.toSet())
                : Collections.emptySet();

        String previousPerms = role.getPermissions().stream()
                .map(Permission::getCodigo)
                .sorted()
                .collect(Collectors.joining(", "));

        Set<Permission> updatedPermissions = new HashSet<>();
        if (permissionCodes != null) {
            for (String code : permissionCodes) {
                if (code == null || code.isBlank()) continue;
                String normalizedCode = code.trim().toUpperCase();

                if (!actorIsSuperAdmin && "SUPERADMIN_ACCESS".equalsIgnoreCase(normalizedCode)) {
                    auditService.logAction(
                            adminId, adminName, adminRole,
                            "PRIVILEGE_ESCALATION_BLOCKED", "SEGURIDAD", "Role", String.valueOf(role.getId()),
                            "Intento bloqueado de asignar SUPERADMIN_ACCESS por actor " + adminRole,
                            previousPerms, normalizedCode, "DENEGADO", request
                    );
                    throw new org.springframework.security.access.AccessDeniedException(
                            "Acceso denegado: No está permitido asignar privilegios de SuperAdministrador (SUPERADMIN_ACCESS)."
                    );
                }

                Permission perm = permissionRepository.findByCodigo(normalizedCode)
                        .orElseThrow(() -> new RuntimeException("Permiso no válido o inexistente en el catálogo RBAC: " + normalizedCode));

                // Si el rol destino es el propio rol del actor (o cualquier rol cuando el actor no es SUPERADMIN),
                // el actor NO puede agregar permisos que superen su propio alcance actual y no estuvieran ya asignados al rol destino.
                boolean targetAlreadyHadPerm = role.getPermissions() != null &&
                        role.getPermissions().stream().anyMatch(p -> p.getCodigo().equalsIgnoreCase(normalizedCode));
                if (!actorIsSuperAdmin && !actorAllowedCodes.contains(normalizedCode) && !targetAlreadyHadPerm) {
                    auditService.logAction(
                            adminId, adminName, adminRole,
                            "PRIVILEGE_ESCALATION_BLOCKED", "SEGURIDAD", "Role", String.valueOf(role.getId()),
                            "Intento bloqueado de otorgar permiso fuera del alcance del actor (" + normalizedCode + ") al rol " + role.getNombre(),
                            previousPerms, normalizedCode, "DENEGADO", request
                    );
                    throw new org.springframework.security.access.AccessDeniedException(
                            "Acceso denegado: No puede otorgar el permiso '" + normalizedCode + "' porque excede su propio alcance de privilegios."
                    );
                }

                updatedPermissions.add(perm);
            }
        }

        role.setPermissions(updatedPermissions);
        Role saved = roleRepository.save(role);

        String newPerms = saved.getPermissions().stream()
                .map(Permission::getCodigo)
                .sorted()
                .collect(Collectors.joining(", "));

        // Invalidate active sessions for all users with this role ONLY if permissions actually changed
        if (!previousPerms.equals(newPerms)) {
            List<User> affectedUsers = userRepository.findByRoleId(saved.getId());
            for (User u : affectedUsers) {
                sessionService.revokeAllUserSessions(u.getId(), "ACTUALIZACION_PERMISOS_ROL (" + saved.getNombre() + ")", adminName, request);
            }
        }

        auditService.logAction(
                adminId,
                adminName,
                adminRole,
                "ROLE_PERMISSIONS_UPDATED",
                "ROLES",
                "Role",
                String.valueOf(saved.getId()),
                "Permisos actualizados para el rol " + saved.getNombre() + " (" + updatedPermissions.size() + " permisos)",
                previousPerms,
                newPerms,
                "EXITOSO",
                request
        );

        long count = userRepository.countByRoleId(saved.getId());
        return new RoleDTO(saved, count);
    }

    @Transactional
    public RoleDTO updateRoleStatus(Long roleId, Boolean activo, String adminEmail, HttpServletRequest request) {
        Role role = roleRepository.findById(roleId)
                .orElseThrow(() -> new RuntimeException("Rol no encontrado con ID: " + roleId));

        User admin = userRepository.findByEmail(adminEmail).orElse(null);
        String adminRole = admin != null && admin.getRole() != null ? admin.getRole().getNombre() : "ADMINISTRADOR";
        boolean actorIsSuperAdmin = "SUPERADMIN".equalsIgnoreCase(adminRole);

        if (!actorIsSuperAdmin && "SUPERADMIN".equalsIgnoreCase(role.getNombre())) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Acceso denegado: El rol ADMINISTRADOR no está autorizado para modificar el estado del rol SUPERADMIN."
            );
        }

        if (("ADMINISTRADOR".equalsIgnoreCase(role.getNombre()) || "SUPERADMIN".equalsIgnoreCase(role.getNombre()))
                && Boolean.FALSE.equals(activo)) {
            throw new RuntimeException("No es posible desactivar el rol " + role.getNombre() + " del sistema");
        }

        if (Boolean.FALSE.equals(activo)) {
            long assignedUsers = userRepository.countByRoleId(roleId);
            if (assignedUsers > 0) {
                throw new RuntimeException("No se puede desactivar un rol que tiene " + assignedUsers + " usuario(s) asignado(s)");
            }
        }

        String prevStatus = role.getActivo() ? "ACTIVO" : "INACTIVO";
        role.setActivo(activo);
        Role saved = roleRepository.save(role);
        String newStatus = saved.getActivo() ? "ACTIVO" : "INACTIVO";

        Long adminId = admin != null ? admin.getId() : null;
        String adminName = admin != null ? admin.getNombre() : "ADMIN";

        auditService.logAction(
                adminId,
                adminName,
                adminRole,
                Boolean.TRUE.equals(activo) ? "ROLE_ENABLED" : "ROLE_DISABLED",
                "ROLES",
                "Role",
                String.valueOf(saved.getId()),
                "Cambio de estado de rol: " + saved.getNombre() + " -> " + newStatus,
                prevStatus,
                newStatus,
                "EXITOSO",
                request
        );

        long count = userRepository.countByRoleId(saved.getId());
        return new RoleDTO(saved, count);
    }
}
