package com.exportrace.service;

import com.exportrace.dto.AnnulDocumentRequestDTO;
import com.exportrace.dto.LotDocumentDTO;
import com.exportrace.dto.UpdateDocumentMetadataRequestDTO;
import com.exportrace.entity.Document;
import com.exportrace.entity.Lot;
import com.exportrace.entity.LotStatus;
import com.exportrace.entity.SanitaryCertification;
import com.exportrace.repository.DocumentRepository;
import com.exportrace.repository.LotRepository;
import com.exportrace.repository.SanitaryCertificationRepository;
import jakarta.persistence.OptimisticLockException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class DocumentService {

    /**
     * Tipos documentales obligatorios aprobados (OBS-RC3-02 Opción A) para habilitar
     * READY_FOR_CERTIFICATION y para iniciar certificación sanitaria SANIPES.
     */
    public static final List<String> REQUIRED_CERTIFICATION_DOC_TYPES = List.of(
            "DECLARACION_JURADA",
            "TICKET_PESAJE"
    );

    private static final Set<String> PRODUCCION_DOC_TYPES = Set.of(
            "DECLARACION_JURADA", "TICKET_PESAJE", "OTRO"
    );
    private static final Set<String> LOGISTICA_DOC_TYPES = Set.of(
            "CERTIFICADO_ORIGEN", "REGISTRO_SANITARIO", "OTRO"
    );
    private static final Set<String> QA_BASE_DOC_TYPES = Set.of(
            "INFORME_ENSAYO", "REGISTRO_SANITARIO", "OTRO"
    );

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private LotRepository lotRepository;

    @Autowired
    private SanitaryCertificationRepository sanitaryCertificationRepository;

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private AuditService auditService;

    @Autowired
    private LotConcurrencyLockRegistry lotConcurrencyLockRegistry;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    @Lazy
    private LotStateMachineService lotStateMachineService;

    private TransactionTemplate txTemplate() {
        return new TransactionTemplate(transactionManager);
    }

    public List<LotDocumentDTO> getDocumentsByLotId(Long lotId) {
        return documentRepository.findByLoteIdOrderByFechaSubidaDesc(lotId).stream()
                .map(LotDocumentDTO::new)
                .toList();
    }

    public List<LotDocumentDTO> getActiveDocumentsByLotId(Long lotId) {
        return documentRepository.findByLoteIdAndActiveTrue(lotId).stream()
                .filter(Document::isOperationalActive)
                .map(LotDocumentDTO::new)
                .toList();
    }

    public Document getDocumentById(Long documentId) {
        return documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Documento no encontrado con ID: " + documentId));
    }

    /**
     * Carga y versionamiento seguro de documentos PDF con validación de magic bytes (RF-27, BR-P0-003, OBS-RC4-01).
     * Nunca reactiva ni sobrescribe versiones previamente anuladas (ANNULLED).
     */
    public LotDocumentDTO uploadDocumentFile(Long lotId, MultipartFile file, String tipo, String userEmail, String userRole) {
        return uploadDocumentFile(lotId, file, tipo, userEmail, userRole, null, null, null, false);
    }

    public LotDocumentDTO uploadDocumentFile(
            Long lotId,
            MultipartFile file,
            String tipo,
            String userEmail,
            String userRole,
            String replacementReason,
            Long expectedDocumentId,
            Long expectedLockVersion,
            boolean explicitReplace) {
        String normalizedRole = normalizeRole(userRole);
        boolean defaultCanAnnul = "ADMINISTRADOR".equals(normalizedRole) || "SUPERADMIN".equals(normalizedRole);
        return uploadDocumentFile(
                lotId, file, tipo, userEmail, userRole, replacementReason, expectedDocumentId, expectedLockVersion, explicitReplace, defaultCanAnnul);
    }

    /**
     * Reutiliza el flujo único de carga versionada para soportar "Reemplazar archivo" con motivo obligatorio,
     * control de concurrencia (expectedDocumentId + expectedLockVersion), separación de funciones por rol/estado
     * y conservación íntegra del historial y SHA-256 previos.
     */
    public LotDocumentDTO uploadDocumentFile(
            Long lotId,
            MultipartFile file,
            String tipo,
            String userEmail,
            String userRole,
            String replacementReason,
            Long expectedDocumentId,
            Long expectedLockVersion,
            boolean explicitReplace,
            boolean hasDocumentAnnulAuthority) {
        String cleanReplaceReason = null;
        if (explicitReplace || (replacementReason != null && !replacementReason.isBlank())) {
            cleanReplaceReason = validateMandatoryJustification(replacementReason, "reemplazo");
        }
        final String finalReason = cleanReplaceReason;
        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> uploadDocumentFileInternal(
                        lotId, file, tipo, userEmail, userRole, finalReason, expectedDocumentId, expectedLockVersion, explicitReplace, hasDocumentAnnulAuthority))
        );
    }

    private LotDocumentDTO uploadDocumentFileInternal(
            Long lotId,
            MultipartFile file,
            String tipo,
            String userEmail,
            String userRole,
            String replacementReason,
            Long expectedDocumentId,
            Long expectedLockVersion,
            boolean explicitReplace,
            boolean hasDocumentAnnulAuthority) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        validateLotStateForDocumentMutation(lot, "adjuntar ni reemplazar documentos");

        String docType = tipo != null && !tipo.isBlank() ? tipo.trim().toUpperCase() : "DECLARACION_JURADA";
        validateRoleCompetencyAndLotStateForMutation(lot, docType, userRole, hasDocumentAnnulAuthority,
                explicitReplace ? "reemplazar documentos" : "cargar documentos");

        List<Document> existingVersions = documentRepository.findByLoteIdAndTipoOrderByVersionDesc(lotId, docType);
        Document currentActive = existingVersions.stream()
                .filter(Document::isOperationalActive)
                .findFirst()
                .orElse(null);

        if (explicitReplace) {
            if (currentActive == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "CONFLICTO DE CONCURRENCIA: No existe una versión vigente (ACTIVE) de " + docType
                                + " para reemplazar (pudo haber sido anulada por otro usuario). Cargue una nueva versión.");
            }
            if (expectedDocumentId != null && !expectedDocumentId.equals(currentActive.getId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "CONFLICTO DE CONCURRENCIA: El documento ya fue reemplazado por una versión más reciente (v"
                                + currentActive.getVersion() + "). Actualice el expediente antes de reintentar.");
            }
            if (expectedLockVersion != null && !expectedLockVersion.equals(currentActive.getLockVersion())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "CONFLICTO DE CONCURRENCIA: El documento fue modificado o reemplazado por otro usuario. Actualice el expediente antes de reintentar.");
            }
        } else if (currentActive != null && hasValidPhysicalFile(currentActive)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Ya existe una versión vigente (v" + currentActive.getVersion() + ") de " + docType
                            + ". Para sustituirla debe utilizar el flujo explícito de 'Reemplazar archivo' indicando el motivo y control de versión.");
        }

        // 1. Guardar archivo físico ANTES de mutar BD: si falla validación (%PDF-, tamaño o storage), se conserva intacto el estado anterior
        FileStorageService.StoredFile storedFile = fileStorageService.storeDocument(file, "documents/lot_" + lotId);

        // 2. Gestionar versionamiento inmutable sin alterar versiones ANNULLED ni reactivar previas
        int nextVersion = 1;
        String previousVersionRef = null;
        if (!existingVersions.isEmpty()) {
            nextVersion = existingVersions.get(0).getVersion() + 1;
            if (currentActive != null) {
                previousVersionRef = "v" + currentActive.getVersion() + " (id=" + currentActive.getId()
                        + ", sha256=" + (currentActive.getSha256() != null ? currentActive.getSha256() : "N/A") + ")";
            }
            for (Document prev : existingVersions) {
                if (!prev.isAnnulled() && prev.isOperationalActive()) {
                    prev.setActive(false);
                    prev.setDocumentStatus("SUPERSEDED");
                }
            }
            documentRepository.saveAll(existingVersions);
        }

        // 3. Crear entidad Document nueva en estado ACTIVE (sin sobrescribir el archivo físico previo)
        Document doc = new Document();
        doc.setLote(lot);
        doc.setNombre(storedFile.originalFileName());
        doc.setTipo(docType);
        doc.setVersion(nextVersion);
        doc.setSha256(storedFile.sha256());
        doc.setMimeType("application/pdf");
        doc.setFileSize(storedFile.fileSize());
        doc.setFilePath(storedFile.relativeStoragePath());
        doc.setUrl("/api/documents/download/" + storedFile.storedFileName());
        doc.setActive(true);
        doc.setDocumentStatus("ACTIVE");
        doc.setSubidoPor(userEmail != null ? userEmail : "sistema@exportrace.pe");
        doc.setFechaSubida(LocalDateTime.now());

        Document savedDoc = documentRepository.saveAndFlush(doc);
        savedDoc.setUrl("/api/documents/" + savedDoc.getId() + "/download");
        savedDoc = documentRepository.saveAndFlush(savedDoc);

        // 4. Auditoría forense inmutable
        String actor = userEmail != null ? userEmail : "SYSTEM";
        String actorRole = userRole != null ? userRole : "PRODUCCION";
        String auditAction = explicitReplace ? "DOCUMENT_REPLACED"
                : (nextVersion > 1 ? "DOCUMENT_VERSION_CREATED" : "DOCUMENT_UPLOADED");
        String detail = explicitReplace
                ? "Reemplazo controlado de " + docType + " en lote " + lot.getCodigo()
                        + ": anterior " + (previousVersionRef != null ? previousVersionRef : "N/A")
                        + " -> nueva v" + nextVersion + " ('" + savedDoc.getNombre() + "', SHA-256: " + storedFile.sha256()
                        + "). Motivo: " + replacementReason
                : "Documento " + docType + " v" + nextVersion + " cargado para lote " + lot.getCodigo()
                        + " (SHA-256: " + storedFile.sha256() + ")"
                        + (replacementReason != null ? ". Motivo: " + replacementReason : "");

        auditService.logAction(
                null,
                actor,
                actorRole,
                auditAction,
                "DOCUMENTACION",
                "Document",
                savedDoc.getId().toString(),
                detail,
                previousVersionRef,
                "ACTIVE (v" + nextVersion + ")",
                "EXITOSO",
                null
        );

        // Separación de funciones (RC.4): si un documento P0 obligatorio es reemplazado en un estado
        // post-validación (READY_FOR_CERTIFICATION / IN_CERTIFICATION), revertir a OBSERVED y suspender
        // certificación SOLICITADO para impedir que el nuevo PDF omita re-verificación QA.
        boolean isMandatoryType = REQUIRED_CERTIFICATION_DOC_TYPES.stream()
                .anyMatch(t -> t.equalsIgnoreCase(docType));
        if (explicitReplace && isMandatoryType) {
            LotStatus lotStatus = LotStatus.fromString(lot.getEstado());
            if (lotStatus == LotStatus.READY_FOR_CERTIFICATION || lotStatus == LotStatus.IN_CERTIFICATION) {
                sanitaryCertificationRepository.findByLoteId(lot.getId()).ifPresent(cert -> {
                    if ("SOLICITADO".equalsIgnoreCase(cert.getEstado())) {
                        cert.setEstado("OBSERVADO");
                        sanitaryCertificationRepository.save(cert);
                    }
                });
                lotStateMachineService.transition(
                        lot,
                        LotStatus.OBSERVED,
                        actor,
                        actorRole,
                        "Reevaluación P0 obligatoria: reemplazo de documento obligatorio "
                                + docType + " v" + nextVersion + " en estado post-validación. Motivo: " + replacementReason
                );
            }
        }

        return new LotDocumentDTO(savedDoc);
    }

    /**
     * Edición restringida de metadatos no críticos de trazabilidad (solo nombre descriptivo .pdf).
     * Nunca permite alterar tipo, versión, SHA-256, ruta física, estado documental ni autoría original.
     */
    public LotDocumentDTO updateDocumentMetadata(
            Long documentId,
            UpdateDocumentMetadataRequestDTO req,
            String userEmail,
            String userRole) {
        String normalizedRole = normalizeRole(userRole);
        boolean defaultCanAnnul = "ADMINISTRADOR".equals(normalizedRole) || "SUPERADMIN".equals(normalizedRole);
        return updateDocumentMetadata(documentId, req, userEmail, userRole, defaultCanAnnul);
    }

    public LotDocumentDTO updateDocumentMetadata(
            Long documentId,
            UpdateDocumentMetadataRequestDTO req,
            String userEmail,
            String userRole,
            boolean hasDocumentAnnulAuthority) {
        String cleanReason = validateMandatoryJustification(req != null ? req.getReason() : null, "edición");
        String cleanName = sanitizeDisplayFileName(req != null ? req.getName() : null);

        Long lotId = documentRepository.findById(documentId)
                .map(d -> d.getLote() != null ? d.getLote().getId() : null)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Documento no encontrado con ID: " + documentId));

        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> updateDocumentMetadataInternal(documentId, req, cleanName, cleanReason, userEmail, userRole, hasDocumentAnnulAuthority))
        );
    }

    private LotDocumentDTO updateDocumentMetadataInternal(
            Long documentId,
            UpdateDocumentMetadataRequestDTO req,
            String cleanName,
            String cleanReason,
            String userEmail,
            String userRole,
            boolean hasDocumentAnnulAuthority) {
        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Documento no encontrado con ID: " + documentId));

        if (req != null && req.getExpectedLockVersion() != null
                && !req.getExpectedLockVersion().equals(doc.getLockVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "CONFLICTO DE CONCURRENCIA: El documento fue modificado por otro usuario. Actualice el expediente antes de editar.");
        }

        if (doc.isAnnulled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "No se pueden editar metadatos de un documento ANULADO.");
        }
        if (!doc.isOperationalActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Solo se pueden editar metadatos permitidos de la versión vigente (ACTIVE).");
        }

        Lot lot = lotRepository.findById(doc.getLote().getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote asociado no encontrado."));
        validateLotStateForDocumentMutation(lot, "editar metadatos de documentos");
        validateRoleCompetencyAndLotStateForMutation(lot, doc.getTipo(), userRole, hasDocumentAnnulAuthority,
                "editar metadatos de documentos");

        String oldName = doc.getNombre();
        doc.setNombre(cleanName);
        Document saved;
        try {
            saved = documentRepository.saveAndFlush(doc);
        } catch (ObjectOptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "CONFLICTO DE CONCURRENCIA: El documento fue modificado simultáneamente por otro usuario.");
        }

        String actor = userEmail != null && !userEmail.isBlank() ? userEmail.trim() : "sistema@exportrace.pe";
        String actorRole = userRole != null && !userRole.isBlank() ? userRole.trim().toUpperCase().replace("ROLE_", "") : "PRODUCCION";

        auditService.logAction(
                null,
                actor,
                actorRole,
                "DOCUMENT_METADATA_UPDATED",
                "DOCUMENTACION",
                "Document",
                saved.getId().toString(),
                "Actualización de nombre descriptivo en documento " + saved.getTipo() + " v" + saved.getVersion()
                        + " del lote " + lot.getCodigo() + " (SHA-256 intacto: " + saved.getSha256()
                        + "). Motivo: " + cleanReason,
                oldName,
                cleanName,
                "EXITOSO",
                null
        );

        return new LotDocumentDTO(saved);
    }

    private String sanitizeDisplayFileName(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El nombre descriptivo del documento es obligatorio.");
        }
        String clean = rawName.trim().replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]+", "_").replaceAll("\\s+", " ");
        if (clean.contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El nombre del documento contiene secuencias no permitidas.");
        }
        if (!clean.toLowerCase().endsWith(".pdf")) {
            clean = clean + ".pdf";
        }
        if (clean.length() < 5 || clean.length() > 180) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El nombre del documento debe tener entre 5 y 180 caracteres.");
        }
        return clean;
    }

    /**
     * Carga de metadata de documento (compatibilidad REST y fixtures).
     * Siempre crea una nueva versión (v+1); nunca reactiva una versión anulada.
     */
    public LotDocumentDTO uploadDocumentMetadata(Long lotId, Document docReq, String userEmail, String userRole) {
        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> uploadDocumentMetadataInternal(lotId, docReq, userEmail, userRole))
        );
    }

    private LotDocumentDTO uploadDocumentMetadataInternal(Long lotId, Document docReq, String userEmail, String userRole) {
        Lot lot = lotRepository.findById(lotId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote no encontrado con ID: " + lotId));

        validateLotStateForDocumentMutation(lot, "adjuntar ni modificar documentos");

        String docType = docReq.getTipo() != null && !docReq.getTipo().isBlank() ? docReq.getTipo().trim().toUpperCase() : "DECLARACION_JURADA";

        List<Document> existingVersions = documentRepository.findByLoteIdAndTipoOrderByVersionDesc(lotId, docType);
        int nextVersion = 1;
        if (!existingVersions.isEmpty()) {
            nextVersion = existingVersions.get(0).getVersion() + 1;
            for (Document prev : existingVersions) {
                if (!prev.isAnnulled()) {
                    prev.setActive(false);
                    prev.setDocumentStatus("SUPERSEDED");
                }
            }
            documentRepository.saveAll(existingVersions);
        }

        Document doc = new Document();
        doc.setLote(lot);
        doc.setNombre(docReq.getNombre() != null ? docReq.getNombre() : "documento_" + docType.toLowerCase() + ".pdf");
        doc.setTipo(docType);
        doc.setVersion(nextVersion);
        doc.setUrl(docReq.getUrl() != null ? docReq.getUrl() : "/documents/" + doc.getNombre());
        doc.setSha256(docReq.getSha256() != null ? docReq.getSha256() : "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        doc.setMimeType("application/pdf");
        doc.setFileSize(docReq.getFileSize() != null ? docReq.getFileSize() : 2500000L);
        doc.setActive(true);
        doc.setDocumentStatus("ACTIVE");
        doc.setSubidoPor(userEmail != null ? userEmail : (docReq.getSubidoPor() != null ? docReq.getSubidoPor() : "sistema@exportrace.pe"));
        doc.setFechaSubida(LocalDateTime.now());

        Document savedDoc = documentRepository.save(doc);

        String auditAction = nextVersion > 1 ? "DOCUMENT_VERSION_CREATED" : "DOCUMENT_UPLOADED";
        auditService.logAction(
                auditAction,
                "DOCUMENTACION",
                "Document",
                savedDoc.getId().toString(),
                "Metadata documento " + docType + " v" + nextVersion + " registrada para lote " + lot.getCodigo(),
                userEmail != null ? userEmail : "SYSTEM",
                userRole != null ? userRole : "PRODUCCION"
        );

        return new LotDocumentDTO(savedDoc);
    }

    /**
     * Anulación lógica documental (OBS-RC4-01 / Bloque A2):
     * - No elimina objetos físicos de Cloudflare R2 ni altera hashes históricos (sha256).
     * - Exige motivo obligatorio validado en longitud y contenido.
     * - Protege lotes certificados, aprobados por SANIPES o despachados (HTTP 409).
     * - Serializa concurrencia con carga, certificación y despacho mediante LotConcurrencyLockRegistry + @Version.
     * - Reevalúa elegibilidad del lote en máquina de estados cuando se anula un documento P0 obligatorio.
     */
    public LotDocumentDTO annulDocument(Long documentId, AnnulDocumentRequestDTO req, String userEmail, String userRole) {
        String cleanReason = validateAnnulmentReason(req != null ? req.getReason() : null);

        Long lotId = documentRepository.findById(documentId)
                .map(d -> d.getLote() != null ? d.getLote().getId() : null)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Documento no encontrado con ID: " + documentId));

        return lotConcurrencyLockRegistry.executeWithLotLock(lotId, () ->
                txTemplate().execute(status -> annulDocumentInternal(documentId, req, cleanReason, userEmail, userRole))
        );
    }

    private LotDocumentDTO annulDocumentInternal(
            Long documentId,
            AnnulDocumentRequestDTO req,
            String cleanReason,
            String userEmail,
            String userRole) {

        Document doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Documento no encontrado con ID: " + documentId));

        if (req != null && req.getExpectedLockVersion() != null
                && !req.getExpectedLockVersion().equals(doc.getLockVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "CONFLICTO DE CONCURRENCIA: El documento fue modificado por otro usuario. Actualice el expediente antes de intentar anularlo.");
        }

        if (doc.isAnnulled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El documento '" + doc.getNombre() + "' (v" + doc.getVersion() + ") ya se encuentra ANULADO.");
        }

        if (!doc.isOperationalActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Solo se pueden anular lógicamente documentos vigentes (ACTIVE). La versión v" + doc.getVersion()
                            + " ya fue reemplazada (SUPERSEDED) y permanece en el historial inmutable.");
        }

        Lot lot = lotRepository.findById(doc.getLote().getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Lote asociado no encontrado."));

        // Protección estricta de lotes certificados, con SANIPES aprobado o despachados (A2-08, A2-09)
        validateLotStateForDocumentMutation(lot, "anular documentos");

        String actor = (userEmail != null && !userEmail.isBlank()) ? userEmail.trim() : "sistema@exportrace.pe";
        String actorRole = (userRole != null && !userRole.isBlank()) ? userRole.trim().toUpperCase().replace("ROLE_", "") : "QA";
        LocalDateTime now = LocalDateTime.now();

        doc.setActive(false);
        doc.setDocumentStatus("ANNULLED");
        doc.setAnnulledReason(cleanReason);
        doc.setAnnulledBy(actor);
        doc.setAnnulledRole(actorRole);
        doc.setAnnulledAt(now);

        Document saved;
        try {
            saved = documentRepository.saveAndFlush(doc);
        } catch (ObjectOptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "CONFLICTO DE CONCURRENCIA: El documento fue anulado o modificado simultáneamente por otro usuario.");
        }

        // Auditoría forense inmutable (conserva nombre, tipo, versión, SHA-256 original, actor, fecha y motivo)
        auditService.logAction(
                null,
                actor,
                actorRole,
                "DOCUMENT_ANNULLED",
                "DOCUMENTACION",
                "Document",
                saved.getId().toString(),
                "Anulación lógica del documento " + saved.getTipo() + " v" + saved.getVersion()
                        + " ('" + saved.getNombre() + "') en lote " + lot.getCodigo()
                        + ". SHA-256 histórico preservado: " + (saved.getSha256() != null ? saved.getSha256() : "N/A")
                        + ". Motivo: " + cleanReason,
                "ACTIVE (v" + saved.getVersion() + ")",
                "ANNULLED",
                "EXITOSO",
                null
        );

        // Reevaluación de elegibilidad del lote si se anuló un documento P0 obligatorio
        boolean isMandatoryType = REQUIRED_CERTIFICATION_DOC_TYPES.stream()
                .anyMatch(t -> t.equalsIgnoreCase(saved.getTipo()));
        if (isMandatoryType) {
            boolean hasAnotherActiveOfSameType = documentRepository.findByLoteId(lot.getId()).stream()
                    .filter(d -> !d.getId().equals(saved.getId()))
                    .filter(Document::isOperationalActive)
                    .anyMatch(d -> saved.getTipo().equalsIgnoreCase(d.getTipo()));

            LotStatus lotStatus = LotStatus.fromString(lot.getEstado());
            if (!hasAnotherActiveOfSameType
                    && (lotStatus == LotStatus.READY_FOR_CERTIFICATION || lotStatus == LotStatus.IN_CERTIFICATION)) {
                // Suspender solicitud de certificación pendiente si existía en estado SOLICITADO (A4 / OBS-RC4-01)
                sanitaryCertificationRepository.findByLoteId(lot.getId()).ifPresent(cert -> {
                    if ("SOLICITADO".equalsIgnoreCase(cert.getEstado())) {
                        cert.setEstado("OBSERVADO");
                        sanitaryCertificationRepository.save(cert);
                    }
                });
                lotStateMachineService.transition(
                        lot,
                        LotStatus.OBSERVED,
                        actor,
                        actorRole,
                        "Reevaluación automática P0: anulación lógica de documento obligatorio "
                                + saved.getTipo() + " v" + saved.getVersion() + ". Motivo: " + cleanReason
                );
            }
        }

        return new LotDocumentDTO(saved);
    }

    private String validateAnnulmentReason(String rawReason) {
        return validateMandatoryJustification(rawReason, "anulación");
    }

    private String validateMandatoryJustification(String rawReason, String actionLabel) {
        if (rawReason == null || rawReason.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El motivo de " + actionLabel + " es obligatorio y debe explicar claramente el cambio.");
        }
        String clean = rawReason.trim().replaceAll("\\s+", " ");
        if (clean.length() < 15) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El motivo de " + actionLabel + " debe tener al menos 15 caracteres descriptivos.");
        }
        if (clean.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El motivo de " + actionLabel + " no puede superar los 500 caracteres.");
        }
        String[] words = clean.split(" ");
        long meaningfulWords = java.util.Arrays.stream(words)
                .filter(w -> w.matches(".*[\\p{L}\\p{N}].*"))
                .count();
        Set<Character> distinctAlnum = new HashSet<>();
        for (char c : clean.toLowerCase().toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                distinctAlnum.add(c);
            }
        }
        if (meaningfulWords < 2 || distinctAlnum.size() < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El motivo de " + actionLabel + " debe contener una justificación descriptiva real (no caracteres repetitivos o vacíos).");
        }
        return clean;
    }

    public record DocumentDownload(Document document, Resource resource, String integrityStatus) {}

    public record DocumentVerificationResult(
            Long documentId,
            String name,
            String documentStatus,
            String availabilityStatus,
            String integrityStatus,
            String registeredSha256,
            String computedSha256,
            String message
    ) {}

    public DocumentDownload downloadDocumentById(Long documentId) {
        Document doc = getDocumentById(documentId);
        if (doc.isAnnulled()) {
            auditService.logAction(
                    "DOCUMENT_ANNULLED_DOWNLOAD_BLOCKED",
                    "DOCUMENTACION",
                    "Document",
                    doc.getId().toString(),
                    "Intento de descarga operativa bloqueado sobre documento ANULADO " + doc.getTipo() + " v" + doc.getVersion() + " ('" + doc.getNombre() + "').",
                    "SYSTEM",
                    "SYSTEM"
            );
            throw new ResponseStatusException(HttpStatus.GONE,
                    "Descarga operativa denegada: el documento '" + doc.getNombre() + "' (v" + doc.getVersion() + ") fue ANULADO lógicamente.");
        }
        if (doc.getFilePath() == null || doc.getFilePath().trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "El documento '" + doc.getNombre() + "' no tiene un archivo físico disponible para descarga.");
        }
        Resource resource = fileStorageService.loadFileAsResource(doc.getFilePath());
        String integrityStatus = "UNCHECKED";
        if (doc.getSha256() != null && !doc.getSha256().trim().isEmpty()) {
            try (java.io.InputStream is = resource.getInputStream()) {
                String actualSha = fileStorageService.calculateSha256(is);
                if (doc.getSha256().equalsIgnoreCase(actualSha)) {
                    integrityStatus = "VERIFIED";
                } else {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "ALERTA DE INTEGRIDAD: El archivo '" + doc.getNombre() + "' no coincide con el hash SHA-256 registrado.");
                }
            } catch (ResponseStatusException rse) {
                throw rse;
            } catch (Exception e) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "No se pudo verificar la integridad del documento en almacenamiento persistente.");
            }
        }
        return new DocumentDownload(doc, resource, integrityStatus);
    }

    /**
     * Verificación bajo demanda (1 documento) de disponibilidad física e integridad SHA-256.
     * Mantiene el estado documental (ACTIVE/SUPERSEDED/ANNULLED) estrictamente separado de la
     * disponibilidad física e integridad del archivo (OBS-RC3-01 / OBS-RC4-01).
     */
    public DocumentVerificationResult verifyDocument(Long documentId) {
        Document doc = getDocumentById(documentId);
        String docStatus = doc.getResolvedDocumentStatus();
        String registeredSha = doc.getSha256();
        if (doc.getFilePath() == null || doc.getFilePath().trim().isEmpty()) {
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(), docStatus,
                    "UNAVAILABLE", "UNAVAILABLE",
                    registeredSha, null,
                    "Registro documental histórico sin archivo físico asociado."
            );
        }

        Resource resource;
        try {
            resource = fileStorageService.loadFileAsResource(doc.getFilePath());
        } catch (ResponseStatusException rse) {
            if (rse.getStatusCode().value() == 404) {
                return new DocumentVerificationResult(
                        doc.getId(), doc.getNombre(), docStatus,
                        "UNAVAILABLE", "UNAVAILABLE",
                        registeredSha, null,
                        "El archivo físico no existe en almacenamiento persistente. Puede regularizarlo cargando una nueva versión."
                );
            }
            if (rse.getStatusCode().value() == 503) {
                return new DocumentVerificationResult(
                        doc.getId(), doc.getNombre(), docStatus,
                        "STORAGE_UNAVAILABLE", "STORAGE_UNAVAILABLE",
                        registeredSha, null,
                        "El almacenamiento persistente es temporalmente inaccesible. Intente verificar nuevamente más tarde."
                );
            }
            throw rse;
        }

        if (registeredSha == null || registeredSha.trim().isEmpty()) {
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(), docStatus,
                    "AVAILABLE", "UNCHECKED",
                    null, null,
                    "Archivo disponible, pero sin hash SHA-256 registrado en metadatos."
            );
        }

        try (java.io.InputStream is = resource.getInputStream()) {
            String computedSha = fileStorageService.calculateSha256(is);
            if (registeredSha.equalsIgnoreCase(computedSha)) {
                return new DocumentVerificationResult(
                        doc.getId(), doc.getNombre(), docStatus,
                        "AVAILABLE", "VERIFIED",
                        registeredSha, computedSha,
                        "Archivo disponible e integridad criptográfica SHA-256 verificada."
                );
            }
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(), docStatus,
                    "AVAILABLE", "COMPROMISED",
                    registeredSha, computedSha,
                    "ALERTA: El archivo existe pero su hash SHA-256 no coincide con el registrado en metadatos."
            );
        } catch (Exception e) {
            return new DocumentVerificationResult(
                    doc.getId(), doc.getNombre(), docStatus,
                    "STORAGE_UNAVAILABLE", "STORAGE_UNAVAILABLE",
                    registeredSha, null,
                    "No se pudo leer el contenido binario para verificar integridad."
            );
        }
    }

    /**
     * Evalúa a nivel de metadatos si el lote tiene versiones ACTIVE (no anuladas ni reemplazadas)
     * con referencia física y SHA-256 para TODOS los tipos P0 obligatorios (DECLARACION_JURADA + TICKET_PESAJE).
     */
    public boolean hasCompleteActiveP0DocumentMetadata(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return false;
        }
        List<Document> operationalActive = docs.stream()
                .filter(Document::isOperationalActive)
                .toList();

        for (String requiredType : REQUIRED_CERTIFICATION_DOC_TYPES) {
            boolean found = operationalActive.stream()
                    .filter(d -> d.getTipo() != null && requiredType.equalsIgnoreCase(d.getTipo().trim()))
                    .anyMatch(d -> d.getFilePath() != null && !d.getFilePath().trim().isEmpty()
                            && d.getFileSize() != null && d.getFileSize() > 0
                            && d.getSha256() != null && !d.getSha256().trim().isEmpty());
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * Regla centralizada P0 (OBS-RC3-02 Opción A + OBS-RC4-01):
     * Exige versión ACTIVE (excluyendo explícitamente ANNULLED y SUPERSEDED), con archivo físico disponible
     * e integridad SHA-256 verificada para CADA tipo documental obligatorio:
     *   - DECLARACION_JURADA
     *   - TICKET_PESAJE
     */
    public void validateRequiredCertificationDocuments(Lot lot) {
        if (lot == null || lot.getId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Lote inválido para validación documental.");
        }

        List<Document> activeDocs = documentRepository.findByLoteId(lot.getId()).stream()
                .filter(Document::isOperationalActive)
                .toList();

        java.util.List<String> failureReasons = new java.util.ArrayList<>();

        for (String requiredType : REQUIRED_CERTIFICATION_DOC_TYPES) {
            List<Document> candidates = activeDocs.stream()
                    .filter(d -> d.getTipo() != null && requiredType.equalsIgnoreCase(d.getTipo().trim()))
                    .sorted((a, b) -> Integer.compare(
                            b.getVersion() != null ? b.getVersion() : 0,
                            a.getVersion() != null ? a.getVersion() : 0))
                    .toList();

            if (candidates.isEmpty()) {
                failureReasons.add(requiredType + " (faltante, anulado o sin versión activa)");
                continue;
            }

            boolean satisfied = false;
            boolean sawCompromised = false;
            boolean sawUnavailable = false;
            boolean sawUnverifiedHash = false;

            for (Document candidate : candidates) {
                boolean hasValidMetadataRef = candidate.getFilePath() != null
                        && !candidate.getFilePath().trim().isEmpty()
                        && candidate.getFileSize() != null
                        && candidate.getFileSize() > 0
                        && candidate.getSha256() != null
                        && !candidate.getSha256().trim().isEmpty();

                if (!hasValidMetadataRef) {
                    sawUnavailable = true;
                    continue;
                }

                DocumentVerificationResult verification = verifyDocument(candidate.getId());
                if ("STORAGE_UNAVAILABLE".equals(verification.availabilityStatus())
                        || "STORAGE_UNAVAILABLE".equals(verification.integrityStatus())) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                            "BLOQUEO P0: El almacenamiento persistente de documentos no está disponible temporalmente. No fue posible verificar la documentación obligatoria ("
                                    + requiredType + ") para el lote " + lot.getCodigo()
                                    + ". Los archivos no han sido marcados como perdidos; intente nuevamente cuando se restablezca el almacenamiento.");
                }
                if ("AVAILABLE".equals(verification.availabilityStatus())
                        && "VERIFIED".equals(verification.integrityStatus())) {
                    satisfied = true;
                    break;
                }
                if ("COMPROMISED".equals(verification.integrityStatus())) {
                    sawCompromised = true;
                } else if ("UNAVAILABLE".equals(verification.availabilityStatus())) {
                    sawUnavailable = true;
                } else {
                    sawUnverifiedHash = true;
                }
            }

            if (!satisfied) {
                if (sawCompromised) {
                    failureReasons.add(requiredType + " (integridad SHA-256 comprometida)");
                } else if (sawUnavailable) {
                    failureReasons.add(requiredType + " (archivo físico inexistente o registro ficticio)");
                } else if (sawUnverifiedHash) {
                    failureReasons.add(requiredType + " (integridad SHA-256 no verificada)");
                } else {
                    failureReasons.add(requiredType + " (no válido)");
                }
            }
        }

        if (!failureReasons.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "BLOQUEO P0: No se puede avanzar/iniciar certificación porque la documentación obligatoria del expediente digital está incompleta o no verificable. "
                            + "Se requieren versiones activas, disponibles e íntegras de DECLARACION_JURADA y TICKET_PESAJE. Detalle: "
                            + String.join("; ", failureReasons) + ".");
        }
    }

    public Resource downloadDocumentFile(String storedFileName) {
        if (storedFileName == null || storedFileName.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nombre de archivo no especificado.");
        }
        String cleanName = storedFileName.trim();
        if (cleanName.contains("..") || cleanName.contains("/") || cleanName.contains("\\")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nombre de archivo inválido (ruta no permitida).");
        }
        Document matched = documentRepository.findFirstByUrlEndingWithOrderByFechaSubidaDesc("/" + cleanName)
                .orElseGet(() -> documentRepository.findFirstByFilePathEndingWithOrderByFechaSubidaDesc("/" + cleanName)
                        .orElseGet(() -> documentRepository.findFirstByFilePathEndingWithOrderByFechaSubidaDesc(cleanName)
                                .orElse(null)));

        if (matched != null && matched.isAnnulled()) {
            auditService.logAction(
                    "DOCUMENT_ANNULLED_DOWNLOAD_BLOCKED",
                    "DOCUMENTACION",
                    "Document",
                    matched.getId().toString(),
                    "Intento de descarga operativa directa por nombre bloqueado sobre documento ANULADO '" + matched.getNombre() + "'.",
                    "SYSTEM",
                    "SYSTEM"
            );
            throw new ResponseStatusException(HttpStatus.GONE,
                    "Descarga operativa denegada: el documento '" + matched.getNombre() + "' fue ANULADO lógicamente.");
        }

        if (matched == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Documento no encontrado en el registro oficial del expediente.");
        }
        if (matched.getFilePath() != null && !matched.getFilePath().trim().isEmpty()) {
            return fileStorageService.loadFileAsResource(matched.getFilePath());
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                "El documento registrado no dispone de archivo binario asociado.");
    }

    private void validateLotStateForDocumentMutation(Lot lot, String actionLabel) {
        LotStatus current = LotStatus.fromString(lot.getEstado());
        if (current == LotStatus.CERTIFIED || current == LotStatus.READY_FOR_DISPATCH || current == LotStatus.DISPATCHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se pueden " + actionLabel + " para un lote en estado " + current.getEtiqueta() + ". El expediente está bloqueado para garantizar inmutabilidad.");
        }
        if (current == LotStatus.CANCELLED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: El lote " + lot.getCodigo() + " se encuentra ANULADO.");
        }
        if (current == LotStatus.REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: El lote " + lot.getCodigo() + " fue RECHAZADO definitivamente.");
        }

        SanitaryCertification cert = sanitaryCertificationRepository.findByLoteId(lot.getId()).orElse(null);
        if (cert != null && "APROBADO".equalsIgnoreCase(cert.getEstado())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "BLOQUEO P0: No se pueden " + actionLabel + " porque el lote " + lot.getCodigo()
                            + " cuenta con Certificación Sanitaria SANIPES APROBADA (" + cert.getNumeroCertificado() + ").");
        }
    }

    private String normalizeRole(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            return "";
        }
        return rawRole.trim().toUpperCase().replace("ROLE_", "");
    }

    private boolean hasValidPhysicalFile(Document doc) {
        if (doc == null || doc.getFilePath() == null || doc.getFilePath().trim().isEmpty()) {
            return false;
        }
        try {
            Resource res = fileStorageService.loadFileAsResource(doc.getFilePath());
            return res != null && res.exists();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Separación de funciones y mínimo privilegio documental (RC.4):
     * - Valida competencia por tipo documental según el rol.
     * - Protege expedientes ya validados (READY_FOR_CERTIFICATION / IN_CERTIFICATION) frente a mutaciones de operarios.
     */
    private void validateRoleCompetencyAndLotStateForMutation(
            Lot lot,
            String rawDocType,
            String userRole,
            boolean hasDocumentAnnulAuthority,
            String actionLabel) {
        String role = normalizeRole(userRole);
        String docType = rawDocType != null ? rawDocType.trim().toUpperCase() : "OTRO";
        LotStatus current = LotStatus.fromString(lot.getEstado());
        boolean isPostValidation = current == LotStatus.READY_FOR_CERTIFICATION || current == LotStatus.IN_CERTIFICATION;

        if ("SUPERADMIN".equals(role) || "ADMINISTRADOR".equals(role)) {
            return;
        }

        if ("PRODUCCION".equals(role)) {
            if (!PRODUCCION_DOC_TYPES.contains(docType)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Permiso denegado: PRODUCCION solo puede gestionar documentos de su competencia (DECLARACION_JURADA, TICKET_PESAJE, OTRO), no " + docType + ".");
            }
            if (isPostValidation) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "BLOQUEO DE SEPARACIÓN DE FUNCIONES: No puede " + actionLabel + " en un expediente ya validado por QA ("
                                + current.getEtiqueta() + "). Solicite intervención a Responsable QA o ADMINISTRADOR.");
            }
            return;
        }

        if ("LOGISTICA".equals(role)) {
            if (!LOGISTICA_DOC_TYPES.contains(docType)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Permiso denegado: LOGISTICA solo puede gestionar documentos de su competencia (CERTIFICADO_ORIGEN, REGISTRO_SANITARIO, OTRO) y no puede alterar " + docType + ".");
            }
            return;
        }

        if ("QA".equals(role)) {
            if (!hasDocumentAnnulAuthority) {
                if (!QA_BASE_DOC_TYPES.contains(docType)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "Permiso denegado: QA operativo solo puede gestionar documentos técnicos de calidad (INFORME_ENSAYO, REGISTRO_SANITARIO, OTRO), no " + docType + ".");
                }
                if (isPostValidation) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "BLOQUEO DE SEPARACIÓN DE FUNCIONES: El expediente ya se encuentra en " + current.getEtiqueta()
                                    + ". Solo un Responsable QA expresamente autorizado o ADMINISTRADOR puede modificar documentos en estados post-validación.");
                }
            }
            return;
        }

        throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Permiso denegado: el rol " + (role.isEmpty() ? "DESCONOCIDO" : role) + " no está autorizado para " + actionLabel + ".");
    }
}
