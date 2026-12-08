package com.exportrace.service;

import com.exportrace.config.JiraProperties;
import com.exportrace.dto.SupportAttachmentDTO;
import com.exportrace.entity.IncidentReport;
import com.exportrace.entity.ServiceRequest;
import com.exportrace.entity.SupportAttachment;
import com.exportrace.entity.User;
import com.exportrace.entity.enums.AttachmentVisibility;
import com.exportrace.entity.enums.JiraSyncStatus;
import com.exportrace.entity.enums.SupportEntityType;
import com.exportrace.repository.IncidentReportRepository;
import com.exportrace.repository.ServiceRequestRepository;
import com.exportrace.repository.SupportAttachmentRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Orquestador de evidencias del Centro de Soporte (Bloque A5 / OBS-RC4-03).
 *
 * Responsabilidades:
 * - Almacenar evidencias múltiples (hasta 5 por ticket, máx. 25 MB acumulados) en Cloudflare R2 privado / disco persistente.
 * - Persistir metadatos 1:N en support_attachments con SHA-256, visibilidad (PUBLIC/INTERNAL) y prevención de duplicados.
 * - Sincronizar cada evidencia individualmente hacia Jira Service Management (2 pasos oficiales) con reintentos e idempotencia.
 * - Aplicar RBAC estricto por propietario, rol administrativo y visibilidad interna.
 * - Emitir auditoría completa de carga, descarga, denegación, sincronización y error.
 * - Aislamiento estricto: opera únicamente sobre prefijos 'incidents' y 'service-requests' (nunca documentos sanitarios ni QA).
 */
@Service
public class SupportAttachmentService {

    private static final Logger log = LoggerFactory.getLogger(SupportAttachmentService.class);

    public static final int MAX_ATTACHMENTS_PER_TICKET = 5;
    public static final long MAX_TOTAL_BYTES_PER_TICKET = 25L * 1024L * 1024L; // 25 MB
    private static final Set<JiraSyncStatus> PENDING_SYNC_STATUSES = EnumSet.of(
            JiraSyncStatus.PENDING,
            JiraSyncStatus.RETRY_PENDING,
            JiraSyncStatus.ERROR
    );

    @Autowired
    private SupportAttachmentRepository supportAttachmentRepository;

    @Autowired
    private IncidentReportRepository incidentReportRepository;

    @Autowired
    private ServiceRequestRepository serviceRequestRepository;

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private JiraAttachmentClient jiraAttachmentClient;

    @Autowired
    private JiraProperties jiraProperties;

    @Autowired
    private AuditService auditService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    public record PreparedAttachment(
            FileStorageService.StoredFile storedFile,
            AttachmentVisibility visibility
    ) {}

    public record DownloadedSupportAttachment(
            Resource resource,
            String originalName,
            String mimeType,
            String sha256
    ) {}

    public AttachmentVisibility parseAndAuthorizeVisibility(String rawVisibility, String actorRole) {
        if (rawVisibility == null || rawVisibility.isBlank()) {
            return AttachmentVisibility.PUBLIC;
        }
        AttachmentVisibility requested;
        try {
            requested = AttachmentVisibility.valueOf(rawVisibility.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Visibilidad de evidencia no válida. Valores permitidos: PUBLIC, INTERNAL.");
        }
        if (requested == AttachmentVisibility.INTERNAL && !isAdminRole(actorRole)) {
            throw new AccessDeniedException(
                    "Acceso denegado: Solo ADMINISTRADOR o SUPERADMIN pueden adjuntar evidencias de visibilidad INTERNAL.");
        }
        return requested;
    }

    /**
     * Valida cuotas y persiste archivos binarios en almacenamiento persistente (R2 privado / disco)
     * ANTES de abrir la transacción corta de base de datos.
     */
    public List<PreparedAttachment> validateAndStoreFiles(
            SupportEntityType entityType,
            Long existingEntityId,
            List<MultipartFile> rawFiles,
            AttachmentVisibility visibility) {

        List<MultipartFile> nonEmpty = filterNonEmptyFiles(rawFiles);
        if (nonEmpty.isEmpty()) {
            return List.of();
        }

        List<SupportAttachment> existing = existingEntityId != null
                ? supportAttachmentRepository.findByEntityTypeAndEntityIdOrderByCreatedAtAsc(entityType, existingEntityId)
                : List.of();

        if (existing.size() + nonEmpty.size() > MAX_ATTACHMENTS_PER_TICKET) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Se excede el límite máximo de " + MAX_ATTACHMENTS_PER_TICKET + " evidencias por ticket.");
        }

        long accumulatedSize = existing.stream()
                .mapToLong(a -> a.getFileSize() != null ? a.getFileSize() : 0L)
                .sum();
        for (MultipartFile mf : nonEmpty) {
            accumulatedSize += mf.getSize();
        }
        if (accumulatedSize > MAX_TOTAL_BYTES_PER_TICKET) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "El tamaño acumulado de evidencias supera el máximo permitido de 25 MB por ticket.");
        }

        String subDir = entityType == SupportEntityType.SERVICE_REQUEST ? "service-requests" : "incidents";
        List<PreparedAttachment> stored = new ArrayList<>();
        Set<String> seenHashesInBatch = new java.util.HashSet<>();
        Set<String> existingHashes = existing.stream()
                .map(SupportAttachment::getSha256)
                .collect(Collectors.toSet());

        try {
            for (MultipartFile file : nonEmpty) {
                String candidateHash = computeMultipartSha256(file);
                if (existingHashes.contains(candidateHash) || !seenHashesInBatch.add(candidateHash)) {
                    // Evidencia idéntica ya presente en este ticket o duplicada en el mismo lote: omitir sin error ni copia redundante
                    log.info("[SupportAttachmentService] Archivo duplicado (sha256={}) omitido para {} #{}",
                            candidateHash, entityType, existingEntityId);
                    continue;
                }
                FileStorageService.StoredFile sf = storeSingleSupportFile(file, subDir);
                stored.add(new PreparedAttachment(sf, visibility != null ? visibility : AttachmentVisibility.PUBLIC));
            }
            return stored;
        } catch (RuntimeException ex) {
            // Limpieza best-effort de binarios recién escritos si falla la validación de un archivo posterior del lote
            for (PreparedAttachment p : stored) {
                try {
                    fileStorageService.deleteFile(p.storedFile().relativeStoragePath());
                } catch (Exception ignored) {
                    // No ocultar la excepción principal
                }
            }
            throw ex;
        }
    }

    /**
     * Registra en BD los metadatos 1:N de evidencias recién almacenadas (debe invocarse dentro de transacción).
     */
    public List<SupportAttachment> registerStoredAttachmentsInTx(
            SupportEntityType entityType,
            Long entityId,
            String ticketCode,
            String jiraIssueKey,
            List<PreparedAttachment> prepared,
            User actor,
            String actorName,
            String actorRole,
            HttpServletRequest httpRequest) {

        if (prepared == null || prepared.isEmpty()) {
            return List.of();
        }

        List<SupportAttachment> savedList = new ArrayList<>();
        for (PreparedAttachment item : prepared) {
            FileStorageService.StoredFile sf = item.storedFile();
            Optional<SupportAttachment> duplicateOpt = supportAttachmentRepository
                    .findByEntityTypeAndEntityIdAndSha256(entityType, entityId, sf.sha256());
            if (duplicateOpt.isPresent()) {
                savedList.add(duplicateOpt.get());
                continue;
            }

            SupportAttachment att = new SupportAttachment();
            att.setEntityType(entityType);
            att.setEntityId(entityId);
            att.setOriginalName(sf.originalFileName());
            att.setStoredPath(sf.relativeStoragePath());
            att.setMimeType(sf.mimeType());
            att.setFileSize(sf.fileSize());
            att.setSha256(sf.sha256());
            att.setVisibility(item.visibility());
            att.setSyncStatus(JiraSyncStatus.PENDING);
            att.setSyncAttempts(0);
            att.setJiraIssueKey(jiraIssueKey);
            att.setUploadedByUserId(actor.getId());
            att.setUploadedByEmail(actor.getEmail());
            att.setPiiPurged(Boolean.FALSE);

            SupportAttachment saved = supportAttachmentRepository.saveAndFlush(att);
            savedList.add(saved);

            String metadata = String.format(
                    "ticketCode=%s, entityType=%s, attachmentId=%d, name=%s, size=%d, sha256=%s, visibility=%s",
                    ticketCode, entityType.name(), saved.getId(), saved.getOriginalName(),
                    saved.getFileSize(), saved.getSha256(), saved.getVisibility().name()
            );
            auditService.logAction(
                    actor.getId(),
                    actorName,
                    actorRole,
                    "SUPPORT_ATTACHMENT_UPLOADED",
                    "SOPORTE",
                    "SupportAttachment",
                    String.valueOf(saved.getId()),
                    "Evidencia adjunta registrada para " + ticketCode + ": " + saved.getOriginalName(),
                    null,
                    metadata,
                    "EXITOSO",
                    httpRequest
            );
        }
        return savedList;
    }

    /**
     * Sincroniza individualmente todas las evidencias pendientes de una incidencia o solicitud hacia Jira Service Management.
     * Garantiza:
     * - Transacciones cortas desacopladas de las llamadas HTTP a Jira.
     * - Idempotencia (omite las ya sincronizadas; verifica existencia previa en Jira al reintentar).
     * - Tolerancia a fallo parcial (un archivo fallido no bloquea los restantes).
     * - Verificación de integridad SHA-256 antes de transferir el binario.
     */
    public boolean syncPendingAttachmentsForEntity(
            SupportEntityType entityType,
            Long entityId,
            String ticketCode,
            String jiraIssueKey,
            Long actorUserId,
            String actorName,
            String actorRole,
            HttpServletRequest httpRequest) {

        if (!jiraProperties.isEnabled() || jiraIssueKey == null || jiraIssueKey.isBlank()) {
            return false;
        }

        List<SupportAttachment> allAttachments = transactionTemplate.execute(status -> {
            List<SupportAttachment> rows = supportAttachmentRepository
                    .findByEntityTypeAndEntityIdOrderByCreatedAtAsc(entityType, entityId);
            for (SupportAttachment row : rows) {
                if (row.getJiraIssueKey() == null || row.getJiraIssueKey().isBlank()) {
                    row.setJiraIssueKey(jiraIssueKey);
                    supportAttachmentRepository.save(row);
                }
            }
            supportAttachmentRepository.flush();
            return rows;
        });

        if (allAttachments == null || allAttachments.isEmpty()) {
            return true;
        }

        String resolvedActor = (actorName != null && !actorName.isBlank()) ? actorName : "SISTEMA_SYNC";
        String resolvedRole = (actorRole != null && !actorRole.isBlank()) ? actorRole : "SISTEMA";

        boolean allSynced = true;
        for (SupportAttachment att : allAttachments) {
            if (Boolean.TRUE.equals(att.getPiiPurged())) {
                continue;
            }
            if (att.getSyncStatus() == JiraSyncStatus.SYNCED
                    && att.getJiraAttachmentId() != null && !att.getJiraAttachmentId().isBlank()) {
                continue;
            }

            boolean syncedOne = syncSingleAttachment(
                    att, ticketCode, jiraIssueKey, actorUserId, resolvedActor, resolvedRole, httpRequest
            );
            if (!syncedOne) {
                allSynced = false;
            }
        }

        updateParentAttachmentSummaryFlag(entityType, entityId);
        return allSynced;
    }

    private boolean syncSingleAttachment(
            SupportAttachment snapshot,
            String ticketCode,
            String jiraIssueKey,
            Long actorUserId,
            String actorName,
            String actorRole,
            HttpServletRequest httpRequest) {

        // 1. Idempotencia en reintento: si ya hubo intento previo, verificar si el adjunto ya existe en Jira antes de reenviar
        if (snapshot.getSyncAttempts() != null && snapshot.getSyncAttempts() > 0) {
            Optional<JiraAttachmentClient.ExistingJiraAttachment> existingOpt =
                    jiraAttachmentClient.findExistingAttachment(
                            jiraIssueKey, snapshot.getOriginalName(), snapshot.getFileSize());
            if (existingOpt.isPresent()) {
                JiraAttachmentClient.ExistingJiraAttachment existing = existingOpt.get();
                markAttachmentSynced(
                        snapshot.getId(), jiraIssueKey, snapshot.getJiraTempAttachmentId(),
                        existing.jiraAttachmentId(), ticketCode, actorUserId, actorName, actorRole, httpRequest, true
                );
                return true;
            }
        }

        // 2. Leer binario desde R2 / disco persistente y verificar integridad SHA-256 (ITSM-12)
        byte[] bytes;
        try {
            Resource res = fileStorageService.loadFileAsResource(snapshot.getStoredPath());
            try (InputStream is = res.getInputStream()) {
                bytes = is.readAllBytes();
            }
            String actualSha = sha256Hex(bytes);
            if (snapshot.getSha256() != null && !snapshot.getSha256().equalsIgnoreCase(actualSha)) {
                markAttachmentFailed(
                        snapshot.getId(), jiraIssueKey, JiraSyncStatus.ERROR,
                        "Integridad SHA-256 comprometida en almacenamiento origen; sincronización cancelada.",
                        ticketCode, actorUserId, actorName, actorRole, httpRequest
                );
                return false;
            }
        } catch (Exception ex) {
            String safeErr = jiraAttachmentClient.sanitizeErrorMessage(
                    "No se pudo leer la evidencia desde almacenamiento persistente: " + ex.getMessage());
            markAttachmentFailed(
                    snapshot.getId(), jiraIssueKey, JiraSyncStatus.RETRY_PENDING, safeErr,
                    ticketCode, actorUserId, actorName, actorRole, httpRequest
            );
            return false;
        }

        // 3. Ejecutar flujo oficial JSM de 2 pasos fuera de transacción de BD
        boolean isPublic = snapshot.getVisibility() != AttachmentVisibility.INTERNAL;
        JiraAttachmentClient.AttachmentSyncOutcome outcome = jiraAttachmentClient.attachFileToCustomerRequest(
                jiraIssueKey,
                bytes,
                snapshot.getOriginalName(),
                snapshot.getMimeType(),
                isPublic,
                ticketCode,
                snapshot.getSha256()
        );

        if (outcome.isSynced()) {
            markAttachmentSynced(
                    snapshot.getId(), jiraIssueKey, outcome.getTempAttachmentId(),
                    outcome.getJiraAttachmentId(), ticketCode, actorUserId, actorName, actorRole, httpRequest, false
            );
            return true;
        }

        markAttachmentFailed(
                snapshot.getId(), jiraIssueKey, outcome.getTargetStatus(), outcome.getSanitizedError(),
                ticketCode, actorUserId, actorName, actorRole, httpRequest
        );
        return false;
    }

    private void markAttachmentSynced(
            Long attachmentId,
            String jiraIssueKey,
            String tempId,
            String jiraAttachmentId,
            String ticketCode,
            Long actorUserId,
            String actorName,
            String actorRole,
            HttpServletRequest httpRequest,
            boolean recoveredExisting) {

        transactionTemplate.executeWithoutResult(status -> {
            SupportAttachment att = supportAttachmentRepository.findById(attachmentId).orElse(null);
            if (att == null) return;
            String prev = att.getSyncStatus() != null ? att.getSyncStatus().name() : "PENDING";
            att.setJiraIssueKey(jiraIssueKey);
            if (tempId != null) att.setJiraTempAttachmentId(tempId);
            att.setJiraAttachmentId(jiraAttachmentId);
            att.setSyncStatus(JiraSyncStatus.SYNCED);
            att.setSyncAttempts((att.getSyncAttempts() != null ? att.getSyncAttempts() : 0) + 1);
            att.setJiraSyncedAt(LocalDateTime.now());
            att.setNextRetryAt(null);
            att.setLastSyncError(null);
            supportAttachmentRepository.saveAndFlush(att);

            String metadata = String.format(
                    "ticketCode=%s, jiraIssueKey=%s, attachmentId=%d, jiraAttachmentId=%s, sha256=%s, visibility=%s, recovered=%s",
                    ticketCode, jiraIssueKey, att.getId(), jiraAttachmentId, att.getSha256(),
                    att.getVisibility().name(), recoveredExisting
            );
            auditService.logAction(
                    actorUserId,
                    actorName,
                    actorRole,
                    "SUPPORT_ATTACHMENT_SYNCED_TO_JIRA",
                    "SOPORTE",
                    "SupportAttachment",
                    String.valueOf(att.getId()),
                    "Evidencia " + att.getOriginalName() + " sincronizada con Jira (" + jiraIssueKey + ")",
                    prev,
                    metadata,
                    "EXITOSO",
                    httpRequest
            );
        });
    }

    private void markAttachmentFailed(
            Long attachmentId,
            String jiraIssueKey,
            JiraSyncStatus targetStatus,
            String sanitizedError,
            String ticketCode,
            Long actorUserId,
            String actorName,
            String actorRole,
            HttpServletRequest httpRequest) {

        transactionTemplate.executeWithoutResult(status -> {
            SupportAttachment att = supportAttachmentRepository.findById(attachmentId).orElse(null);
            if (att == null) return;
            String prev = att.getSyncStatus() != null ? att.getSyncStatus().name() : "PENDING";
            int attempts = (att.getSyncAttempts() != null ? att.getSyncAttempts() : 0) + 1;
            JiraSyncStatus finalStatus = targetStatus != null ? targetStatus : JiraSyncStatus.RETRY_PENDING;
            att.setJiraIssueKey(jiraIssueKey);
            att.setSyncStatus(finalStatus);
            att.setSyncAttempts(attempts);
            att.setLastSyncError(jiraAttachmentClient.sanitizeErrorMessage(sanitizedError));
            att.setNextRetryAt(finalStatus == JiraSyncStatus.RETRY_PENDING
                    ? calculateNextRetryAt(attempts)
                    : null);
            supportAttachmentRepository.saveAndFlush(att);

            String metadata = String.format(
                    "ticketCode=%s, jiraIssueKey=%s, attachmentId=%d, syncStatus=%s, attempts=%d, detail=%s",
                    ticketCode, jiraIssueKey, att.getId(), finalStatus.name(), attempts, att.getLastSyncError()
            );
            auditService.logAction(
                    actorUserId,
                    actorName,
                    actorRole,
                    "SUPPORT_ATTACHMENT_SYNC_FAILED",
                    "SOPORTE",
                    "SupportAttachment",
                    String.valueOf(att.getId()),
                    "Fallo al sincronizar evidencia " + att.getOriginalName() + " hacia Jira (" + jiraIssueKey + ")",
                    prev,
                    metadata,
                    finalStatus.name(),
                    httpRequest
            );
        });
    }

    private void updateParentAttachmentSummaryFlag(SupportEntityType entityType, Long entityId) {
        transactionTemplate.executeWithoutResult(status -> {
            List<SupportAttachment> rows = supportAttachmentRepository
                    .findByEntityTypeAndEntityIdOrderByCreatedAtAsc(entityType, entityId);
            if (rows.isEmpty()) return;
            boolean allSynced = rows.stream()
                    .filter(r -> !Boolean.TRUE.equals(r.getPiiPurged()))
                    .allMatch(r -> r.getSyncStatus() == JiraSyncStatus.SYNCED);
            SupportAttachment first = rows.get(0);
            if (entityType == SupportEntityType.INCIDENT) {
                IncidentReport inc = incidentReportRepository.findById(entityId).orElse(null);
                if (inc != null) {
                    if (inc.getAttachmentOriginalName() == null || inc.getAttachmentOriginalName().isBlank()) {
                        inc.setAttachmentOriginalName(first.getOriginalName());
                        inc.setAttachmentStoredPath(first.getStoredPath());
                        inc.setAttachmentMimeType(first.getMimeType());
                        inc.setAttachmentSize(first.getFileSize());
                        inc.setAttachmentSha256(first.getSha256());
                    }
                    inc.setJiraAttachmentSynced(allSynced);
                    incidentReportRepository.saveAndFlush(inc);
                }
            } else {
                ServiceRequest sr = serviceRequestRepository.findById(entityId).orElse(null);
                if (sr != null) {
                    if (sr.getAttachmentOriginalName() == null || sr.getAttachmentOriginalName().isBlank()) {
                        sr.setAttachmentOriginalName(first.getOriginalName());
                        sr.setAttachmentStoredPath(first.getStoredPath());
                        sr.setAttachmentMimeType(first.getMimeType());
                        sr.setAttachmentSize(first.getFileSize());
                        sr.setAttachmentSha256(first.getSha256());
                    }
                    sr.setJiraAttachmentSynced(allSynced);
                    serviceRequestRepository.saveAndFlush(sr);
                }
            }
        });
    }

    public List<SupportAttachmentDTO> listVisibleAttachments(
            SupportEntityType entityType,
            Long entityId,
            boolean includeInternal) {

        return supportAttachmentRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtAsc(entityType, entityId)
                .stream()
                .filter(att -> includeInternal || att.getVisibility() != AttachmentVisibility.INTERNAL)
                .map(SupportAttachmentDTO::new)
                .collect(Collectors.toList());
    }

    public boolean hasPendingAttachments(SupportEntityType entityType, Long entityId) {
        return supportAttachmentRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtAsc(entityType, entityId)
                .stream()
                .filter(att -> !Boolean.TRUE.equals(att.getPiiPurged()))
                .anyMatch(att -> att.getSyncStatus() != JiraSyncStatus.SYNCED);
    }

    public DownloadedSupportAttachment downloadAttachmentById(
            SupportEntityType entityType,
            Long entityId,
            Long attachmentId,
            String ticketCode,
            User actor,
            String actorName,
            String actorRole,
            HttpServletRequest httpRequest) {

        SupportAttachment att = supportAttachmentRepository
                .findByIdAndEntityTypeAndEntityId(attachmentId, entityType, entityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Evidencia adjunta no encontrada para este ticket."));

        if (att.getVisibility() == AttachmentVisibility.INTERNAL && !isAdminRole(actorRole)) {
            auditAccessDenied(actor, actorName, actorRole, att.getId(), ticketCode,
                    "Intento de descarga de evidencia interna restringida", httpRequest);
            throw new AccessDeniedException(
                    "Acceso denegado: Esta evidencia es de uso interno restringido para el equipo de soporte.");
        }

        if (Boolean.TRUE.equals(att.getPiiPurged())) {
            throw new ResponseStatusException(HttpStatus.GONE,
                    "Esta evidencia fue retirada definitivamente por purga autorizada de datos personales (PII).");
        }

        Resource resource = fileStorageService.loadFileAsResource(att.getStoredPath());
        auditService.logAction(
                actor.getId(),
                actorName,
                actorRole,
                "SUPPORT_ATTACHMENT_DOWNLOADED",
                "SOPORTE",
                "SupportAttachment",
                String.valueOf(att.getId()),
                "Descarga de evidencia " + att.getOriginalName() + " del ticket " + ticketCode,
                null,
                "ticketCode=" + ticketCode + ", attachmentId=" + att.getId() + ", sha256=" + att.getSha256(),
                "EXITOSO",
                httpRequest
        );
        return new DownloadedSupportAttachment(resource, att.getOriginalName(), att.getMimeType(), att.getSha256());
    }

    public void auditAccessDenied(
            User actor,
            String actorName,
            String actorRole,
            Long resourceId,
            String ticketCode,
            String detail,
            HttpServletRequest httpRequest) {
        auditService.logAction(
                actor != null ? actor.getId() : null,
                actorName != null ? actorName : "DESCONOCIDO",
                actorRole != null ? actorRole : "USUARIO",
                "SUPPORT_ATTACHMENT_ACCESS_DENIED",
                "SOPORTE",
                "SupportAttachment",
                resourceId != null ? String.valueOf(resourceId) : "0",
                detail + " (" + ticketCode + ")",
                null,
                "ticketCode=" + ticketCode,
                "DENEGADO",
                httpRequest
        );
    }

    public boolean verifyStoredIntegrity(Long attachmentId) {
        SupportAttachment att = supportAttachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Evidencia no encontrada."));
        if (Boolean.TRUE.equals(att.getPiiPurged())) {
            return false;
        }
        return fileStorageService.verifyIntegrity(att.getStoredPath(), att.getSha256());
    }

    public List<SupportAttachment> findRetryDueAttachments() {
        LocalDateTime now = LocalDateTime.now();
        return supportAttachmentRepository.findBySyncStatusInAndJiraIssueKeyIsNotNull(PENDING_SYNC_STATUSES)
                .stream()
                .filter(att -> !Boolean.TRUE.equals(att.getPiiPurged()))
                .filter(att -> att.getSyncStatus() == JiraSyncStatus.PENDING
                        || (att.getSyncStatus() == JiraSyncStatus.RETRY_PENDING
                            && (att.getNextRetryAt() == null || !att.getNextRetryAt().isAfter(now))))
                .collect(Collectors.toList());
    }

    private FileStorageService.StoredFile storeSingleSupportFile(MultipartFile file, String subDir) {
        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase() : "";
        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename().toLowerCase() : "";
        if (contentType.contains("pdf") || originalFilename.endsWith(".pdf")) {
            return fileStorageService.storeDocument(file, subDir);
        }
        return fileStorageService.storeEvidence(file, subDir);
    }

    private List<MultipartFile> filterNonEmptyFiles(List<MultipartFile> rawFiles) {
        if (rawFiles == null || rawFiles.isEmpty()) {
            return List.of();
        }
        List<MultipartFile> result = new ArrayList<>();
        for (MultipartFile mf : rawFiles) {
            if (mf != null && !mf.isEmpty()) {
                result.add(mf);
            }
        }
        return result;
    }

    private LocalDateTime calculateNextRetryAt(int attempts) {
        long delayMinutes = switch (attempts) {
            case 1 -> 1;
            case 2 -> 5;
            case 3 -> 15;
            default -> 30;
        };
        return LocalDateTime.now().plusMinutes(delayMinutes);
    }

    private String computeMultipartSha256(MultipartFile file) {
        try {
            return sha256Hex(file.getBytes());
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No se pudo leer el contenido del archivo.");
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new RuntimeException("Error calculando SHA-256", ex);
        }
    }

    public static boolean isAdminRole(String roleName) {
        return "ADMINISTRADOR".equalsIgnoreCase(roleName) || "SUPERADMIN".equalsIgnoreCase(roleName);
    }
}
