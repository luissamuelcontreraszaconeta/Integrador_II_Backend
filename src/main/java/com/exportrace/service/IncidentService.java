package com.exportrace.service;

import com.exportrace.config.JiraProperties;
import com.exportrace.dto.CreateIncidentRequest;
import com.exportrace.dto.IncidentDTO;
import com.exportrace.dto.SupportAttachmentDTO;
import com.exportrace.entity.IncidentReport;
import com.exportrace.entity.Lot;
import com.exportrace.entity.SupportAttachment;
import com.exportrace.entity.User;
import com.exportrace.entity.enums.*;
import com.exportrace.repository.IncidentReportRepository;
import com.exportrace.repository.LotRepository;
import com.exportrace.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@Service
public class IncidentService {

    private static final Logger log = LoggerFactory.getLogger(IncidentService.class);
    private static final long IDEMPOTENCY_TTL_MILLIS = 5 * 60 * 1000L;

    private static final class IdempotencyEntry {
        final CompletableFuture<IncidentDTO> future = new CompletableFuture<>();
        volatile long expiresAtMillis;

        IdempotencyEntry(long expiresAtMillis) {
            this.expiresAtMillis = expiresAtMillis;
        }
    }

    private final AtomicLong codeSequenceGenerator = new AtomicLong(0);
    private final Map<String, IdempotencyEntry> idempotencyCache = new ConcurrentHashMap<>();

    @Autowired
    private IncidentReportRepository incidentReportRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private IncidentPriorityService incidentPriorityService;

    @Autowired
    private AuditService auditService;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JiraProperties jiraProperties;

    @Autowired
    private IncidentSyncService incidentSyncService;

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private JiraIncidentService jiraIncidentService;

    @Autowired
    private SupportAttachmentService supportAttachmentService;

    /**
     * Flujo Fase A + Fase C (Manual y Contextual):
     * 1. TRANSACCIÓN LOCAL: Guarda primero IncidentReport, auditoría INCIDENT_CREATED y notificación local.
     * 2. SINCRONIZACIÓN EXTERNA (fuera de la transacción de creación local):
     *    Si JIRA_ENABLED=true, intenta sincronizar con Jira Service Management (Lookup-Before-Create + Create Request).
     *    Si Jira falla o hace timeout, conserva la incidencia local intacta y marca RETRY_PENDING o ERROR.
     */
    public IncidentDTO createIncident(CreateIncidentRequest req, String userEmail, HttpServletRequest httpRequest) {
        return createIncident(req, (List<org.springframework.web.multipart.MultipartFile>) null, null, userEmail, httpRequest);
    }

    public IncidentDTO createIncident(
            CreateIncidentRequest req,
            org.springframework.web.multipart.MultipartFile attachmentFile,
            String userEmail,
            HttpServletRequest httpRequest) {
        List<org.springframework.web.multipart.MultipartFile> files = attachmentFile != null && !attachmentFile.isEmpty()
                ? List.of(attachmentFile)
                : List.of();
        return createIncident(req, files, null, userEmail, httpRequest);
    }

    public IncidentDTO createIncident(
            CreateIncidentRequest req,
            List<org.springframework.web.multipart.MultipartFile> attachmentFiles,
            String rawVisibility,
            String userEmail,
            HttpServletRequest httpRequest) {

        String idempotencyCacheKey = resolveIdempotencyCacheKey(userEmail, httpRequest);
        IdempotencyEntry ownedEntry = null;
        if (idempotencyCacheKey != null) {
            pruneExpiredIdempotencyEntries();
            IdempotencyEntry candidate = new IdempotencyEntry(System.currentTimeMillis() + IDEMPOTENCY_TTL_MILLIS);
            IdempotencyEntry existing = idempotencyCache.putIfAbsent(idempotencyCacheKey, candidate);
            if (existing != null) {
                if (existing.expiresAtMillis > System.currentTimeMillis()) {
                    try {
                        IncidentDTO deduped = existing.future.join();
                        if (deduped != null) {
                            log.info("[IncidentService] Idempotent/concurrent retry detected for key '{}'; returning existing incident {}",
                                    idempotencyCacheKey, deduped.getCode());
                            return deduped;
                        }
                    } catch (CompletionException ce) {
                        // First caller failed; allow fresh attempt by replacing expired/failed entry
                        idempotencyCache.remove(idempotencyCacheKey, existing);
                        existing = idempotencyCache.putIfAbsent(idempotencyCacheKey, candidate);
                        if (existing != null) {
                            return existing.future.join();
                        }
                        ownedEntry = candidate;
                    }
                } else {
                    idempotencyCache.remove(idempotencyCacheKey, existing);
                    if (idempotencyCache.putIfAbsent(idempotencyCacheKey, candidate) == null) {
                        ownedEntry = candidate;
                    }
                }
            } else {
                ownedEntry = candidate;
            }
        }

        try {
            IncidentDTO result = executeCreateIncident(req, attachmentFiles, rawVisibility, userEmail, httpRequest);
            if (ownedEntry != null) {
                ownedEntry.expiresAtMillis = System.currentTimeMillis() + IDEMPOTENCY_TTL_MILLIS;
                ownedEntry.future.complete(result);
            }
            return result;
        } catch (RuntimeException ex) {
            if (ownedEntry != null) {
                idempotencyCache.remove(idempotencyCacheKey, ownedEntry);
                ownedEntry.future.completeExceptionally(ex);
            }
            throw ex;
        }
    }

    private IncidentDTO executeCreateIncident(
            CreateIncidentRequest req,
            List<org.springframework.web.multipart.MultipartFile> attachmentFiles,
            String rawVisibility,
            String userEmail,
            HttpServletRequest httpRequest) {

        User preAuthUser = getActiveAuthenticatedUser(userEmail);
        String preAuthRole = preAuthUser.getRole() != null && preAuthUser.getRole().getNombre() != null
                ? preAuthUser.getRole().getNombre()
                : "USUARIO";
        AttachmentVisibility visibility = supportAttachmentService.parseAndAuthorizeVisibility(rawVisibility, preAuthRole);
        final List<SupportAttachmentService.PreparedAttachment> preparedAttachments =
                supportAttachmentService.validateAndStoreFiles(
                        SupportEntityType.INCIDENT, null, attachmentFiles, visibility);
        final FileStorageService.StoredFile storedAttachment = !preparedAttachments.isEmpty()
                ? preparedAttachments.get(0).storedFile()
                : null;

        LocalCreationContext localContext = null;
        int maxRetries = 5;
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                localContext = transactionTemplate.execute(status ->
                        saveLocalIncidentInTransaction(req, storedAttachment, preparedAttachments, userEmail, httpRequest));
                break;
            } catch (DataIntegrityViolationException dive) {
                log.warn("[IncidentService] Collision detected on incident code generation (attempt {}/{}). Retrying in fresh transaction...",
                        attempt, maxRetries);
                if (attempt == maxRetries) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Conflicto de concurrencia al generar el código único de incidencia. Por favor intente nuevamente.");
                }
            }
        }

        if (localContext == null || localContext.dto == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "No fue posible completar el registro local de la incidencia.");
        }

        boolean includeInternal = SupportAttachmentService.isAdminRole(localContext.reporterRole);
        if (!jiraProperties.isEnabled()) {
            return enrichIncidentDto(localContext.dto, includeInternal);
        }

        try {
            IncidentDTO synced = incidentSyncService.syncIncident(
                    localContext.dto.getId(),
                    localContext.reporterId,
                    localContext.reporterFullName,
                    localContext.reporterRole,
                    httpRequest
            );
            return enrichIncidentDto(synced, includeInternal);
        } catch (Exception ex) {
            log.warn("[IncidentService] La incidencia local {} fue preservada tras una excepción durante la sincronización con Jira.",
                    localContext.dto.getCode());
            IncidentDTO fallback = incidentReportRepository.findById(localContext.dto.getId())
                    .map(IncidentDTO::new)
                    .orElse(localContext.dto);
            return enrichIncidentDto(fallback, includeInternal);
        }
    }

    private LocalCreationContext saveLocalIncidentInTransaction(
            CreateIncidentRequest req,
            FileStorageService.StoredFile storedAttachment,
            List<SupportAttachmentService.PreparedAttachment> preparedAttachments,
            String userEmail,
            HttpServletRequest httpRequest) {
        if (userEmail == null || userEmail.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Autenticación requerida para reportar una incidencia.");
        }

        // 1. Obtener usuario autenticado y verificar que esté activo
        User reporter = userRepository.findByEmail(userEmail.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuario autenticado no encontrado."));

        if (!Boolean.TRUE.equals(reporter.getActivo())) {
            throw new AccessDeniedException("La cuenta de usuario se encuentra desactivada. No puede reportar incidencias.");
        }

        // 2. Validar request
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El cuerpo de la solicitud es obligatorio.");
        }
        if (req.getCategory() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La categoría de la incidencia es obligatoria.");
        }
        if (req.getSummary() == null || req.getSummary().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El resumen de la incidencia es obligatorio.");
        }
        if (req.getDescription() == null || req.getDescription().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La descripción de la incidencia es obligatoria.");
        }
        if (req.getImpact() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El nivel de impacto es obligatorio.");
        }
        if (req.getWorkContinuity() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Debe responder si puede continuar con su trabajo (workContinuity).");
        }

        // 3. Validar relatedLotId o resolver por lotCode si fue proporcionado
        Lot relatedLot = null;
        if (req.getRelatedLotId() != null) {
            relatedLot = lotRepository.findById(req.getRelatedLotId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                            "El lote relacionado con ID " + req.getRelatedLotId() + " no existe en el sistema."));
        } else if (req.getLotCode() != null && !req.getLotCode().isBlank()) {
            relatedLot = lotRepository.findByCodigo(req.getLotCode().trim()).orElse(null);
        }

        // 4. Mapear workContinuity -> IncidentUrgency y calcular Prioridad en IncidentPriorityService
        IncidentUrgency urgency = incidentPriorityService.resolveUrgency(req.getWorkContinuity());
        IncidentPriority priority = incidentPriorityService.calculatePriority(req.getImpact(), urgency);

        // 5. Capturar snapshots del usuario y rol
        String fullName = reporter.getNombre() != null ? reporter.getNombre().trim() : "";
        if (reporter.getApellido() != null && !reporter.getApellido().isBlank()) {
            fullName = (fullName + " " + reporter.getApellido().trim()).trim();
        }
        if (fullName.isEmpty()) {
            fullName = reporter.getEmail();
        }
        String roleName = reporter.getRole() != null && reporter.getRole().getNombre() != null
                ? reporter.getRole().getNombre()
                : "USUARIO";

        String resolvedModule = (req.getModule() != null && !req.getModule().isBlank())
                ? req.getModule().trim().toUpperCase()
                : req.getCategory().getDefaultModule();

        String resolvedRoute = (req.getRoute() != null && !req.getRoute().isBlank())
                ? req.getRoute().trim()
                : "/dashboard";

        LocalDateTime now = LocalDateTime.now();

        // 6. Construir entidad IncidentReport con protección de unicidad en code y correlationId
        String correlationId = generateUniqueCorrelationId();
        String code = generateUniqueIncidentCode();

        IncidentReport incident = new IncidentReport();
        incident.setCode(code);
        incident.setCorrelationId(correlationId);
        incident.setReporterUser(reporter);
        incident.setReporterUsername(fullName);
        incident.setReporterEmail(reporter.getEmail());
        incident.setReporterRole(roleName);
        incident.setCategory(req.getCategory());
        incident.setSummary(req.getSummary().trim());
        incident.setDescription(req.getDescription().trim());
        incident.setImpact(req.getImpact());
        incident.setUrgency(urgency);
        incident.setWorkContinuity(req.getWorkContinuity());
        incident.setPriority(priority);
        incident.setStatus(IncidentStatus.REPORTED);
        incident.setSyncStatus(JiraSyncStatus.PENDING);
        incident.setSyncAttempts(0);
        incident.setModule(resolvedModule);
        incident.setRoute(resolvedRoute);
        incident.setRelatedLot(relatedLot);
        String resolvedLotCode = relatedLot != null ? relatedLot.getCodigo()
                : (req.getLotCode() != null && !req.getLotCode().isBlank() ? req.getLotCode().trim() : null);
        incident.setLotCodeSnapshot(resolvedLotCode);

        String resolvedSource = (req.getSource() != null && "CONTEXTUAL_ERROR".equalsIgnoreCase(req.getSource().trim()))
                ? "CONTEXTUAL_ERROR"
                : "MANUAL_SUPPORT";
        incident.setSource(resolvedSource);
        incident.setActionAttempted(trimOrNull(req.getActionAttempted()));
        incident.setHttpStatus(req.getHttpStatus());
        incident.setErrorCode(trimOrNull(req.getErrorCode()));
        incident.setTechnicalRequestId(trimOrNull(req.getTechnicalRequestId()));
        incident.setSanitizedErrorMessage(trimOrNull(req.getSanitizedErrorMessage()));

        if (storedAttachment != null) {
            incident.setAttachmentOriginalName(storedAttachment.originalFileName());
            incident.setAttachmentStoredPath(storedAttachment.relativeStoragePath());
            incident.setAttachmentMimeType(storedAttachment.mimeType());
            incident.setAttachmentSize(storedAttachment.fileSize());
            incident.setAttachmentSha256(storedAttachment.sha256());
            incident.setJiraAttachmentSynced(false);
        }

        incident.setCreatedAt(now);
        incident.setUpdatedAt(now);
        incident.setSlaFirstResponseTargetAt(incidentPriorityService.calculateFirstResponseTarget(now, priority));
        incident.setSlaResolutionTargetAt(incidentPriorityService.calculateResolutionTarget(now, priority));
        incident.setSlaBreached(false);

        IncidentReport saved = incidentReportRepository.saveAndFlush(incident);

        if (preparedAttachments != null && !preparedAttachments.isEmpty()) {
            supportAttachmentService.registerStoredAttachmentsInTx(
                    SupportEntityType.INCIDENT,
                    saved.getId(),
                    saved.getCode(),
                    saved.getJiraIssueKey(),
                    preparedAttachments,
                    reporter,
                    fullName,
                    roleName,
                    httpRequest
            );
        }

        // 7. Emitir auditoría inmutable INCIDENT_CREATED (sin almacenar descripción completa sensible)
        String auditMetadata = String.format("code=%s, category=%s (%s), impact=%s, urgency=%s, priority=%s, status=%s, syncStatus=%s",
                saved.getCode(),
                saved.getCategory().name(),
                saved.getCategory().getCatalogCode(),
                saved.getImpact().name(),
                saved.getUrgency().name(),
                saved.getPriority().name(),
                saved.getStatus().name(),
                saved.getSyncStatus().name());

        auditService.logAction(
                reporter.getId(),
                fullName,
                roleName,
                "INCIDENT_CREATED",
                "SOPORTE",
                "IncidentReport",
                String.valueOf(saved.getId()),
                "Incidencia registrada localmente: " + saved.getCode() + " [" + saved.getCategory().getLabel() + "]",
                null,
                auditMetadata,
                "EXITOSO",
                httpRequest
        );

        // 8. Crear notificación local reutilizando NotificationService
        String notifPriority = switch (priority) {
            case P1_CRITICAL -> "URGENT";
            case P2_HIGH -> "HIGH";
            case P3_MEDIUM -> "NORMAL";
            case P4_LOW -> "LOW";
        };

        notificationService.createNotification(
                reporter,
                null,
                "Incidencia " + saved.getCode() + " registrada",
                "Incidencia " + saved.getCode() + " registrada correctamente con prioridad " + priority.getLabel() + ".",
                "INFO",
                notifPriority,
                "SOPORTE",
                "IncidentReport",
                saved.getCode(),
                "/support/incidents/" + saved.getId()
        );

        return new LocalCreationContext(new IncidentDTO(saved), reporter.getId(), fullName, roleName);
    }

    private static class LocalCreationContext {
        final IncidentDTO dto;
        final Long reporterId;
        final String reporterFullName;
        final String reporterRole;

        LocalCreationContext(IncidentDTO dto, Long reporterId, String reporterFullName, String reporterRole) {
            this.dto = dto;
            this.reporterId = reporterId;
            this.reporterFullName = reporterFullName;
            this.reporterRole = reporterRole;
        }
    }

    /**
     * Lista únicamente las incidencias reportadas por el usuario autenticado, ordenadas por createdAt DESC.
     */
    @Transactional(readOnly = true)
    public List<IncidentDTO> getMyIncidents(String userEmail) {
        User user = getActiveAuthenticatedUser(userEmail);
        String roleName = user.getRole() != null && user.getRole().getNombre() != null
                ? user.getRole().getNombre()
                : "USUARIO";
        boolean includeInternal = SupportAttachmentService.isAdminRole(roleName);
        return incidentReportRepository.findByReporterUserIdOrderByCreatedAtDesc(user.getId())
                .stream()
                .map(inc -> enrichIncidentDto(new IncidentDTO(inc), includeInternal))
                .collect(Collectors.toList());
    }

    /**
     * Obtiene el detalle de una incidencia aplicando aislamiento estricto por propietario.
     * Usuarios operacionales solo pueden ver sus propias incidencias; si intentan ver una ajena -> HTTP 403 + AuditLog INCIDENT_VIEW_DENIED.
     * ADMINISTRADOR y SUPERADMIN pueden supervisar todas las incidencias.
     */
    @Transactional(noRollbackFor = AccessDeniedException.class)
    public IncidentDTO getIncidentById(Long id, String userEmail, HttpServletRequest httpRequest) {
        User currentUser = getActiveAuthenticatedUser(userEmail);
        IncidentReport incident = incidentReportRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidencia no encontrada con ID: " + id));

        String roleName = currentUser.getRole() != null && currentUser.getRole().getNombre() != null
                ? currentUser.getRole().getNombre()
                : "USUARIO";

        boolean isAdminOrSuperAdmin = "ADMINISTRADOR".equalsIgnoreCase(roleName) || "SUPERADMIN".equalsIgnoreCase(roleName);
        boolean isOwner = incident.getReporterUser() != null
                && incident.getReporterUser().getId() != null
                && incident.getReporterUser().getId().equals(currentUser.getId());

        if (!isOwner && !isAdminOrSuperAdmin) {
            String fullName = currentUser.getNombre() != null ? currentUser.getNombre() : currentUser.getEmail();
            auditService.logAction(
                    currentUser.getId(),
                    fullName,
                    roleName,
                    "INCIDENT_VIEW_DENIED",
                    "SOPORTE",
                    "IncidentReport",
                    String.valueOf(incident.getId()),
                    "Acceso denegado al consultar incidencia ajena: " + incident.getCode(),
                    null,
                    "incidentCode=" + incident.getCode() + ", category=" + incident.getCategory().name() + ", priority=" + incident.getPriority().name(),
                    "DENEGADO",
                    httpRequest
            );
            throw new AccessDeniedException("Acceso denegado: No tiene autorización para consultar incidencias reportadas por otro usuario.");
        }

        return enrichIncidentDto(new IncidentDTO(incident), isAdminOrSuperAdmin);
    }

    /**
     * Consulta administrativa de todas las incidencias para ADMINISTRADOR y SUPERADMIN.
     */
    @Transactional(readOnly = true)
    public List<IncidentDTO> getAllIncidentsForAdmin(String userEmail) {
        User currentUser = getActiveAuthenticatedUser(userEmail);
        String roleName = currentUser.getRole() != null && currentUser.getRole().getNombre() != null
                ? currentUser.getRole().getNombre()
                : "USUARIO";

        if (!"ADMINISTRADOR".equalsIgnoreCase(roleName) && !"SUPERADMIN".equalsIgnoreCase(roleName)) {
            throw new AccessDeniedException("Acceso denegado: Se requiere rol ADMINISTRADOR o SUPERADMIN.");
        }

        return incidentReportRepository.findAllByOrderByCreatedAtDesc()
                .stream()
                .map(inc -> enrichIncidentDto(new IncidentDTO(inc), true))
                .collect(Collectors.toList());
    }

    private IncidentDTO enrichIncidentDto(IncidentDTO dto, boolean includeInternal) {
        if (dto == null || dto.getId() == null) {
            return dto;
        }
        List<SupportAttachmentDTO> list = supportAttachmentService.listVisibleAttachments(
                SupportEntityType.INCIDENT, dto.getId(), includeInternal);
        if (!list.isEmpty()) {
            dto.setAttachments(list);
        }
        return dto;
    }

    private User getActiveAuthenticatedUser(String userEmail) {
        if (userEmail == null || userEmail.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Autenticación requerida.");
        }
        User user = userRepository.findByEmail(userEmail.trim())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuario no encontrado."));
        if (!Boolean.TRUE.equals(user.getActivo())) {
            throw new AccessDeniedException("La cuenta de usuario se encuentra desactivada.");
        }
        return user;
    }

    /**
     * Generación de código correlativo humano (INC-2026-XXXXXX).
     *
     * Nota de arquitectura y concurrencia (Fase A):
     * 1. AtomicLong + synchronized protege la concurrencia de hilos dentro de una única instancia JVM.
     * 2. El constraint UNIQUE(code) en base de datos junto con el bloque de reintento ante
     *    DataIntegrityViolationException constituye la garantía final de integridad en BD.
     * 3. Riesgo / evolución futura: Si el despliegue en Render escala horizontalmente a múltiples
     *    instancias JVM concurrentes, deberá evolucionarse a una secuencia nativa de BD (SEQUENCE)
     *    o tabla correlativa atómica sin introducir arquitectura distribuida compleja en Fase A.
     */
    private synchronized String generateUniqueIncidentCode() {
        long baseCount = incidentReportRepository.count();
        long candidate = Math.max(baseCount + 1, codeSequenceGenerator.incrementAndGet());
        String code;
        do {
            code = String.format("INC-2026-%06d", candidate);
            if (incidentReportRepository.existsByCode(code)) {
                candidate++;
                codeSequenceGenerator.set(candidate);
            } else {
                break;
            }
        } while (true);
        return code;
    }

    private String generateUniqueCorrelationId() {
        String uuid;
        do {
            uuid = UUID.randomUUID().toString();
        } while (incidentReportRepository.existsByCorrelationId(uuid));
        return uuid;
    }

    private String trimOrNull(String val) {
        return (val != null && !val.trim().isEmpty()) ? val.trim() : null;
    }

    public IncidentDTO uploadAttachment(
            Long id,
            org.springframework.web.multipart.MultipartFile file,
            String userEmail,
            HttpServletRequest httpRequest) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Debe proporcionar un archivo o captura válida.");
        }
        return uploadAttachments(id, List.of(file), null, userEmail, httpRequest);
    }

    public IncidentDTO uploadAttachments(
            Long id,
            List<org.springframework.web.multipart.MultipartFile> files,
            String rawVisibility,
            String userEmail,
            HttpServletRequest httpRequest) {

        User currentUser = getActiveAuthenticatedUser(userEmail);
        IncidentReport inc = incidentReportRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Incidencia no encontrada con ID: " + id));

        String roleName = currentUser.getRole() != null && currentUser.getRole().getNombre() != null
                ? currentUser.getRole().getNombre()
                : "USUARIO";
        String fullName = resolveUserDisplayName(currentUser);
        boolean isAdminOrSuperAdmin = SupportAttachmentService.isAdminRole(roleName);
        boolean isOwner = inc.getReporterUser() != null
                && inc.getReporterUser().getId() != null
                && inc.getReporterUser().getId().equals(currentUser.getId());

        if (!isOwner && !isAdminOrSuperAdmin) {
            supportAttachmentService.auditAccessDenied(
                    currentUser, fullName, roleName, inc.getId(), inc.getCode(),
                    "Acceso denegado al adjuntar evidencias en incidencia ajena", httpRequest);
            throw new AccessDeniedException("Acceso denegado: No tiene autorización para adjuntar evidencias a esta incidencia.");
        }

        if (files == null || files.stream().noneMatch(f -> f != null && !f.isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Debe proporcionar al menos un archivo o captura válida.");
        }

        AttachmentVisibility visibility = supportAttachmentService.parseAndAuthorizeVisibility(rawVisibility, roleName);
        List<SupportAttachmentService.PreparedAttachment> prepared =
                supportAttachmentService.validateAndStoreFiles(SupportEntityType.INCIDENT, id, files, visibility);

        IncidentReport updated = transactionTemplate.execute(status -> {
            IncidentReport entity = incidentReportRepository.findById(id).orElseThrow();
            if (!prepared.isEmpty()) {
                supportAttachmentService.registerStoredAttachmentsInTx(
                        SupportEntityType.INCIDENT,
                        entity.getId(),
                        entity.getCode(),
                        entity.getJiraIssueKey(),
                        prepared,
                        currentUser,
                        fullName,
                        roleName,
                        httpRequest
                );
                FileStorageService.StoredFile first = prepared.get(0).storedFile();
                if (entity.getAttachmentStoredPath() == null || entity.getAttachmentStoredPath().isBlank()) {
                    entity.setAttachmentOriginalName(first.originalFileName());
                    entity.setAttachmentStoredPath(first.relativeStoragePath());
                    entity.setAttachmentMimeType(first.mimeType());
                    entity.setAttachmentSize(first.fileSize());
                    entity.setAttachmentSha256(first.sha256());
                }
                entity.setJiraAttachmentSynced(false);
                entity.setUpdatedAt(LocalDateTime.now());
                return incidentReportRepository.saveAndFlush(entity);
            }
            return entity;
        });

        if (jiraProperties.isEnabled() && updated != null && updated.getJiraIssueKey() != null && !updated.getJiraIssueKey().isBlank()) {
            supportAttachmentService.syncPendingAttachmentsForEntity(
                    SupportEntityType.INCIDENT,
                    updated.getId(),
                    updated.getCode(),
                    updated.getJiraIssueKey(),
                    currentUser.getId(),
                    fullName,
                    roleName,
                    httpRequest
            );
        }

        IncidentReport refreshed = incidentReportRepository.findById(id).orElse(updated);
        return enrichIncidentDto(new IncidentDTO(refreshed), isAdminOrSuperAdmin);
    }

    @Transactional(noRollbackFor = AccessDeniedException.class)
    public List<SupportAttachmentDTO> listAttachments(Long id, String userEmail, HttpServletRequest httpRequest) {
        IncidentDTO dto = getIncidentById(id, userEmail, httpRequest);
        return dto.getAttachments();
    }

    public record AttachmentDownload(org.springframework.core.io.Resource resource, String originalName, String mimeType) {}

    @Transactional(noRollbackFor = AccessDeniedException.class)
    public AttachmentDownload downloadAttachmentById(Long id, Long attachmentId, String userEmail, HttpServletRequest httpRequest) {
        User currentUser = getActiveAuthenticatedUser(userEmail);
        IncidentDTO dto = getIncidentById(id, userEmail, httpRequest);
        String roleName = currentUser.getRole() != null && currentUser.getRole().getNombre() != null
                ? currentUser.getRole().getNombre()
                : "USUARIO";
        SupportAttachmentService.DownloadedSupportAttachment downloaded =
                supportAttachmentService.downloadAttachmentById(
                        SupportEntityType.INCIDENT,
                        dto.getId(),
                        attachmentId,
                        dto.getCode(),
                        currentUser,
                        resolveUserDisplayName(currentUser),
                        roleName,
                        httpRequest
                );
        return new AttachmentDownload(downloaded.resource(), downloaded.originalName(), downloaded.mimeType());
    }

    @Transactional(noRollbackFor = AccessDeniedException.class)
    public AttachmentDownload downloadAttachment(Long id, String userEmail, HttpServletRequest httpRequest) {
        User currentUser = getActiveAuthenticatedUser(userEmail);
        IncidentDTO dto = getIncidentById(id, userEmail, httpRequest);
        if (dto.getAttachments() != null && !dto.getAttachments().isEmpty()) {
            return downloadAttachmentById(id, dto.getAttachments().get(0).getId(), userEmail, httpRequest);
        }
        IncidentReport inc = incidentReportRepository.findById(dto.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Incidencia no encontrada."));

        if (inc.getAttachmentStoredPath() == null || inc.getAttachmentStoredPath().isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "La incidencia no posee archivo o captura adjunta.");
        }

        org.springframework.core.io.Resource resource = fileStorageService.loadFileAsResource(inc.getAttachmentStoredPath());
        String mimeType = inc.getAttachmentMimeType() != null ? inc.getAttachmentMimeType() : "application/octet-stream";
        String originalName = inc.getAttachmentOriginalName() != null ? inc.getAttachmentOriginalName() : "evidencia-incidencia.png";
        return new AttachmentDownload(resource, originalName, mimeType);
    }

    private String resolveUserDisplayName(User user) {
        String fullName = user.getNombre() != null ? user.getNombre().trim() : "";
        if (user.getApellido() != null && !user.getApellido().isBlank()) {
            fullName = (fullName + " " + user.getApellido().trim()).trim();
        }
        return fullName.isEmpty() ? user.getEmail() : fullName;
    }

    private FileStorageService.StoredFile storeIncidentAttachment(org.springframework.web.multipart.MultipartFile file) {
        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase() : "";
        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename().toLowerCase() : "";
        if (contentType.contains("pdf") || originalFilename.endsWith(".pdf")) {
            return fileStorageService.storeDocument(file, "incidents");
        }
        return fileStorageService.storeEvidence(file, "incidents");
    }

    private String resolveIdempotencyCacheKey(String userEmail, HttpServletRequest httpRequest) {
        if (httpRequest == null || userEmail == null || userEmail.isBlank()) {
            return null;
        }
        String rawKey = httpRequest.getHeader("X-Idempotency-Key");
        if (rawKey == null || rawKey.trim().length() < 8 || rawKey.trim().length() > 128) {
            return null;
        }
        return userEmail.trim().toLowerCase() + ":" + rawKey.trim();
    }

    private void pruneExpiredIdempotencyEntries() {
        long now = System.currentTimeMillis();
        idempotencyCache.entrySet().removeIf(entry -> entry.getValue().future.isDone() && entry.getValue().expiresAtMillis <= now);
    }
}
