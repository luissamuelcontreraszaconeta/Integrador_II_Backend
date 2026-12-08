package com.exportrace.config;

import com.exportrace.entity.Permission;
import com.exportrace.entity.User;
import com.exportrace.entity.UserModuleAccess;
import com.exportrace.entity.UserPermission;
import com.exportrace.entity.UserSession;
import com.exportrace.repository.UserModuleAccessRepository;
import com.exportrace.repository.UserPermissionRepository;
import com.exportrace.repository.UserRepository;
import com.exportrace.repository.UserSessionRepository;
import com.exportrace.util.JwtUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserModuleAccessRepository userModuleAccessRepository;

    @Autowired
    private UserPermissionRepository userPermissionRepository;

    @Autowired
    private UserSessionRepository userSessionRepository;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && (uri.equals("/actuator") || uri.startsWith("/actuator/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String authHeader = request.getHeader("Authorization");

        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);

            if (jwtUtil.validateToken(token)) {
                String sessionId = jwtUtil.getSessionIdFromToken(token);
                if (sessionId != null && !sessionId.isBlank()) {
                    Optional<UserSession> sessionOpt = userSessionRepository.findById(sessionId);
                    if (sessionOpt.isPresent()) {
                        UserSession session = sessionOpt.get();
                        if ("REVOKED".equalsIgnoreCase(session.getStatus())) {
                            sendUnauthorizedError(response, request.getRequestURI(), "SESSION_REVOKED",
                                    "SESSION_REVOKED: " + (session.getRevocationReason() != null ? session.getRevocationReason() : "La sesión fue revocada por cambio de permisos o seguridad."));
                            return;
                        }
                        if ("EXPIRED".equalsIgnoreCase(session.getStatus())) {
                            sendUnauthorizedError(response, request.getRequestURI(), "SESSION_EXPIRED",
                                    "SESSION_EXPIRED: " + (session.getRevocationReason() != null ? session.getRevocationReason() : "La sesión ha expirado."));
                            return;
                        }
                    }
                }

                String email = jwtUtil.getEmailFromToken(token);

                if (email != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                    Optional<User> userOpt = userRepository.findByEmail(email);

                    if (userOpt.isPresent()) {
                        User user = userOpt.get();

                        // Enforce active status immediately
                        if (Boolean.TRUE.equals(user.getActivo())) {
                            List<GrantedAuthority> authorities = new ArrayList<>();
                            java.util.Set<String> grantedCodes = new java.util.LinkedHashSet<>();

                            if (user.getRole() != null) {
                                String roleName = user.getRole().getNombre();
                                authorities.add(new SimpleGrantedAuthority("ROLE_" + roleName));

                                if (user.getRole().getPermissions() != null) {
                                    for (Permission perm : user.getRole().getPermissions()) {
                                        if (Boolean.TRUE.equals(perm.getActivo()) && grantedCodes.add(perm.getCodigo())) {
                                            authorities.add(new SimpleGrantedAuthority(perm.getCodigo()));
                                        }
                                    }
                                }
                            }

                            // Add individual granular permission grants (user_permissions — RC.4 SoD)
                            List<UserPermission> individualPerms = userPermissionRepository.findByUserIdAndActivoTrue(user.getId());
                            for (UserPermission up : individualPerms) {
                                if (up.getPermission() != null
                                        && Boolean.TRUE.equals(up.getPermission().getActivo())
                                        && grantedCodes.add(up.getPermission().getCodigo())) {
                                    authorities.add(new SimpleGrantedAuthority(up.getPermission().getCodigo()));
                                }
                            }

                            // Add individual module access exceptions (MODULE_<CODE>)
                            List<UserModuleAccess> extraAccesses = userModuleAccessRepository.findByUserIdAndActivoTrue(user.getId());
                            for (UserModuleAccess uma : extraAccesses) {
                                if (uma.getModule() != null) {
                                    authorities.add(new SimpleGrantedAuthority("MODULE_" + uma.getModule().getCodigo()));
                                }
                            }

                            UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
                                    email, null, authorities);
                            authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                            SecurityContextHolder.getContext().setAuthentication(authToken);
                        } else {
                            sendUnauthorizedError(response, request.getRequestURI(), "SESSION_REVOKED",
                                    "SESSION_REVOKED: La cuenta de usuario se encuentra desactivada.");
                            return;
                        }
                    }
                }
            } else if (jwtUtil.isTokenExpired(token)) {
                String uri = request.getRequestURI();
                if (uri != null && !uri.startsWith("/api/auth/") && !uri.startsWith("/api/public/") && !uri.equals("/api/health")) {
                    sendUnauthorizedError(response, uri, "JWT_EXPIRED",
                            "JWT_EXPIRED: El token de acceso ha expirado. Se requiere renovación mediante refresh token.");
                    return;
                }
            }
        }

        filterChain.doFilter(request, response);
    }

    private void sendUnauthorizedError(HttpServletResponse response, String path, String errorCode, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        String safeMsg = message != null ? message.replace("\"", "\\\"") : "No autorizado";
        String safePath = path != null ? path.replace("\"", "\\\"") : "";
        response.getWriter().write(String.format(
                "{\"status\":401,\"error\":\"%s\",\"errorCode\":\"%s\",\"message\":\"%s\",\"path\":\"%s\"}",
                errorCode, errorCode, safeMsg, safePath
        ));
    }
}
